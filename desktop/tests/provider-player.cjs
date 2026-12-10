const assert = require('node:assert/strict');
const { execFile } = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');
const { promisify } = require('node:util');
const { setTimeout: sleep } = require('node:timers/promises');

const powershell = command => promisify(execFile)('powershell.exe',
    ['-NoProfile', '-NonInteractive', '-Command', command], { timeout: 20_000 });
const channels = JSON.parse(fs.readFileSync(path.join(__dirname, '../../app/src/main/assets/bein-web-channels.json'), 'utf8'));

async function browserPids() {
    const { stdout } = await powershell("Get-Process msedge,chrome,firefox,brave,opera -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Id; exit 0");
    return stdout.trim().split(/\s+/).filter(Boolean);
}

async function closePlayer(tools, player) {
    if (tools.processId) {
        const { stdout } = await powershell(`
            $ErrorActionPreference='Stop'
            Add-Type -AssemblyName UIAutomationClient
            Add-Type -AssemblyName UIAutomationTypes
            $form = [System.Windows.Automation.AutomationElement]::FromHandle((Get-Process -Id ${tools.processId}).MainWindowHandle)
            foreach($name in 'Provider player back','Provider player fullscreen','Close provider player') {
                $condition = New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::NameProperty,$name)
                $button = $form.FindFirst([System.Windows.Automation.TreeScope]::Descendants,$condition)
                if (!$button) { throw "Missing native control: $name" }
                Write-Output $button.Current.Name
                if ($name -eq 'Close provider player') {
                    $button.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
                }
            }`);
        assert.match(stdout, /Close provider player/);
    } else {
        await tools.guide.evaluate("call('closeWebPlayer')");
    }
    await tools.waitFor(async () => !(await tools.targets()).some(t => t.id === player.targetId), 8000, 'provider WebView disposal');
}

async function openPlayer(tools, clickExpression) {
    const before = new Set((await tools.targets()).map(t => t.id));
    await tools.guide.evaluate(`(() => {
        const button = ${clickExpression};
        if (!button) throw Error('Provider player button is missing');
        button.click();
    })()`);
    const player = await tools.connect(t => !before.has(t.id) && ['page','webview'].includes(t.type), 12_000);
    return { player, before };
}

const videoState = `(() => {
    const out = [];
    function read(w) {
        try {
            for(const v of w.document.querySelectorAll('video')) {
                out.push({ host: w.location.hostname, width: v.videoWidth, height: v.videoHeight,
                    time: v.currentTime, frames: v.getVideoPlaybackQuality().totalVideoFrames,
                    paused: v.paused, ready: v.readyState, mediaError: v.error?.code || 0 });
            }
            for (let i = 0; i < w.frames.length; i++) read(w.frames[i]);
        } catch {}
    }
    read(window); return out;
})()`;

// Separate observations of real providers, including cross-process media frames, from fixture-backed assertions.
async function measureVideo(player, timeout = 14_000) {
    const until = Date.now() + timeout, sessions = new Map(), first = new Map();
    let latest = [];
    try {
        while (Date.now() < until) {
            const { targetInfos } = await player.send('Target.getTargets');
            for (const target of targetInfos.filter(t => t.type === 'iframe' && !sessions.has(t.targetId))) {
                try {
                    const { sessionId } = await player.send('Target.attachToTarget', { targetId: target.targetId, flatten: true });
                    sessions.set(target.targetId, sessionId);
                } catch { /* The provider can replace a frame while it loads. */ }
            }
            latest = [];
            for (const sessionId of [undefined, ...sessions.values()]) {
                try {
                    const { result } = await player.send('Runtime.evaluate', { expression: videoState, returnByValue: true }, sessionId);
                    for (const state of result.value || []) {
                        latest.push(state);
                        if (!state.width || !state.frames) continue;
                        const key = [sessionId, state.host, state.width].join('|');
                        const previous = first.get(key);
                        if (previous && state.time > previous.time + 1 && state.frames > previous.frames)
                            return { progressed: true, before: previous, after: state };
                        if (!previous) first.set(key, state);
                    }
                } catch { /* A navigated frame can disappear between samples. */ }
            }
            await sleep(700);
        }
        return { progressed: false, latest };
    } finally {
        for (const sessionId of sessions.values()) {
            try { await player.send('Target.detachFromTarget', { sessionId }); } catch {}
        }
    }
}

async function selectNativeOption(processId, keySequence) {
    if (!processId) throw Error('Native source selection requires the packaged app process');
    const keys = { first: '{HOME}{ENTER}', second: '{HOME}{DOWN}{ENTER}', last: '{END}{ENTER}' }[keySequence];
    assert.ok(keys);
    await powershell(`
        $ErrorActionPreference='Stop'
        Add-Type -AssemblyName UIAutomationClient
        Add-Type -AssemblyName UIAutomationTypes
        Add-Type -AssemblyName System.Windows.Forms
        $form = [System.Windows.Automation.AutomationElement]::FromHandle((Get-Process -Id ${processId}).MainWindowHandle)
        $condition = New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::NameProperty,'Provider player sources')
        $until = (Get-Date).AddSeconds(8)
        do {
            $box = $form.FindFirst([System.Windows.Automation.TreeScope]::Descendants,$condition)
            if ($box -and $box.Current.IsEnabled -and !$box.Current.IsOffscreen) { break }
            Start-Sleep -Milliseconds 200
        } while ((Get-Date) -lt $until)
        $box.SetFocus()
        [System.Windows.Forms.SendKeys]::SendWait('${keys}')
    `);
}

async function observeProvider(tools, clickExpression, { viprow = false, existing = false } = {}) {
    let player;
    try {
        if (existing) player = await tools.connect(t => t.id !== tools.guide.targetId && ['page','webview'].includes(t.type), 4000);
        else ({ player } = await openPlayer(tools, clickExpression));
        const playback = await measureVideo(player, viprow ? 8000 : 15_000);
        const info = { host: await player.evaluate('location.hostname'), ...playback };
        if (viprow) {
            info.eventPath = await player.evaluate('location.pathname');
            info.publishedOptions = await player.evaluate(String.raw`Array.from(document.querySelectorAll('.stream-links-menu .stream-dropdown-item[data-uri]'), b =>
                b.getAttribute('data-uri')).filter(path => /^\/[a-z0-9-]+\/[a-z0-9-]+-online-stream-[0-9]+$/.test(path)).slice(0,25)`);
            info.tried = [];
            if (tools.processId) {
                for (const [index, key] of ['first', 'second'].entries()) {
                    if (!info.publishedOptions[index]) break;
                    try {
                        await selectNativeOption(tools.processId, key);
                        await tools.waitFor(() => player.evaluate(`location.pathname === ${JSON.stringify(info.publishedOptions[index])}`),
                            6000, 'published provider option to open');
                        const sample = await measureVideo(player, 10_000);
                        info.tried.push({ path: info.publishedOptions[index], ...sample });
                        if (sample.progressed) { info.progressed = true; break; }
                    } catch (err) { info.tried.push({ path: info.publishedOptions[index], error: err.message }); }
                }
            }
        }
        return info;
    } catch (error) {
        return { progressed: false, error: error.message };
    } finally {
        if (player) {
            try {
                await tools.guide.evaluate("call('closeWebPlayer')");
                await tools.waitFor(async () => !(await tools.targets()).some(t => t.id === player.targetId), 6000, 'provider viewer cleanup');
            } finally { player.close(); }
        }
    }
}

async function verifyViprowPlayer(tools, fixture) {
    const { guide } = tools;
    await guide.evaluate(`document.querySelector('[data-tab="schedule"]').click(); $('search').value = ${JSON.stringify(fixture.home)}; render()`);
    const { player } = await openPlayer(tools, "Array.from(document.querySelectorAll('article.card button')).find(b => /Watch VIPRow event/.test(b.textContent))");
    try {
        const base = 'https://www.viprow.lc' + fixture.page;
        const top = '<!doctype html><title>SportsWave option fixture</title><div class="stream-links-menu">' +
            [97, 98].map(n => '<button class="stream-dropdown-item" data-uri="' + fixture.page + '-' + n + '">Link ' + n + '</button>').join('') + '</div>';
        player.on('Fetch.requestPaused', event => {
            player.send('Fetch.fulfillRequest', { requestId: event.requestId, responseCode: 200,
                responseHeaders: [{ name: 'Content-Type', value: 'text/html' }],
                body: Buffer.from(top).toString('base64') }).catch(() => {});
        });
        await player.send('Network.setCacheDisabled', { cacheDisabled: true });
        await player.send('Fetch.enable', { patterns: [{ urlPattern: base + '*', resourceType: 'Document' }] });
        await player.send('Page.navigate', { url: base });
        await tools.waitFor(() => player.evaluate("document.title === 'SportsWave option fixture'"), 10_000, 'controlled VIPRow event page');
        if (tools.processId) {
            await selectNativeOption(tools.processId, 'last');
            await tools.waitFor(() => player.evaluate(`location.href === ${JSON.stringify(base + '-98')}`), 6000, 'published VIPRow option selected in the native toolbar');
        }
        await closePlayer(tools, player);
        assert.equal(await guide.evaluate("$('search').value"), fixture.home);
        return { sourceSelector: Boolean(tools.processId), returnedToGuide: true };
    } finally {
        player.close();
        await guide.evaluate("call('closeWebPlayer')").catch(() => {});
    }
}

async function verifyProviderPlayer(tools) {
    const page = channels.find(c => c.id === 'freeshot-bein-1');
    const rowButton = `Array.from(document.querySelectorAll('article.card')).find(row =>
        row.querySelector('strong')?.textContent === ${JSON.stringify(page.label)})?.querySelector('button')`;
    const initialBrowsers = await browserPids();
    const { player, before } = await openPlayer(tools, rowButton);
    try {
        let live;
        try { live = await measureVideo(player); } catch (error) { live = { progressed: false, error: error.message }; }
        // CDP serves this local HTML only inside the test instance, at the same fixed entry and embed.
        // The application's real provider profile, document script, navigation and popup handlers still run.
        const embed = 'https://freeshot.live/embed/beINSPORTSAR.php';
        const top = '<!doctype html><title>SportsWave provider fixture</title><header>Menu</header>' +
            '<div class="videoWrapper"><iframe id="thatframe" src="' + embed + '"></iframe></div>' +
            '<aside class="add_banner_section" id="promo" style="position:fixed;inset:0;z-index:999999">Test promotion</aside>';
        player.on('Fetch.requestPaused', event => {
            const html = event.request.url === page.url ? top : '<!doctype html><title>Fixture frame</title>';
            player.send('Fetch.fulfillRequest', { requestId: event.requestId, responseCode: 200,
                responseHeaders: [{ name: 'Content-Type', value: 'text/html; charset=utf-8' }],
                body: Buffer.from(html).toString('base64') }).catch(() => {});
        });
        await player.send('Network.setCacheDisabled', { cacheDisabled: true });
        await player.send('Fetch.enable', { patterns: [page.url, embed].map(urlPattern => ({ urlPattern, resourceType: 'Document' })) });
        await player.send('Page.navigate', { url: page.url });
        await tools.waitFor(() => player.evaluate(`document.title === 'SportsWave provider fixture' &&
            document.elementFromPoint(innerWidth / 2, innerHeight / 2) === document.getElementById('thatframe')`),
            12_000, 'the in-app player to show the fixture frame above the promotion');
        const fixture = await player.evaluate(`(() => {
            const frame = document.querySelector('#thatframe').getBoundingClientRect();
            const promo = document.querySelector('#promo');
            return { frameWidth: frame.width, viewportWidth: innerWidth, frameHeight: frame.height, viewportHeight: innerHeight,
                promoVisible: !!(promo && promo.getBoundingClientRect().width && getComputedStyle(promo).visibility !== 'hidden') };
        })()`);
        assert.ok(fixture.frameWidth >= fixture.viewportWidth * 0.9 && fixture.frameHeight >= fixture.viewportHeight * 0.85);
        assert.equal(fixture.promoVisible, false);
        // Harmless canaries verify that the provider cannot open another window or send commands to the guide.
        await player.evaluate(`(() => {
            window.open('about:blank','_blank');
            try { chrome.webview.postMessage({id: 101, action: 'closeWebPlayer'}); } catch {}
        })()`);
        await sleep(750);
        const extraPages = (await tools.targets()).filter(t => !before.has(t.id) && ['page','webview'].includes(t.type));
        assert.deepEqual(extraPages.map(t => t.id), [player.targetId]);
        await player.evaluate("location.assign('https://sportswave-ad-check.invalid/click')");
        await sleep(300);
        assert.equal(await player.evaluate('location.href'), page.url);
        assert.equal(await tools.guide.evaluate('location.origin'), 'https://sportswave.local');
        const shot = await player.send('Page.captureScreenshot', { format: 'png' });
        fs.writeFileSync(path.join('artifacts', 'windows-native-provider-fixture.png'), Buffer.from(shot.data, 'base64'));
        await closePlayer(tools, player);
        assert.equal(await tools.guide.evaluate("tab === 'channels' && !$('player').open"), true);
        const newBrowsers = (await browserPids()).filter(id => !initialBrowsers.includes(id));
        assert.deepEqual(newBrowsers, []);
        return { fixture, channel: page.label, externalBrowserProcessesStarted: newBrowsers.length, nativeClose: Boolean(tools.processId), live };
    } finally {
        player.close();
        await tools.guide.evaluate("call('closeWebPlayer')").catch(() => {});
    }
}

module.exports = { verifyProviderPlayer, verifyViprowPlayer, observeProvider };
