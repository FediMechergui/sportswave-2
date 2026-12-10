const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const { spawn } = require('node:child_process');
const { verifyProviderPlayer, verifyViprowPlayer, observeProvider } = require('./provider-player.cjs');
const path = require('node:path');
const { setTimeout: sleep } = require('node:timers/promises');

const artifacts = path.resolve('artifacts');
const result = { testedAt: new Date().toISOString(), commit: process.env.GITHUB_SHA || null };
const fixtureId = 'native-smoke-' + crypto.randomUUID();
const title = 'SportsWave native playback check';
const port = Number(process.env.SPORTSWAVE_TEST_PORT || 9227);

async function waitFor(check, milliseconds, description) {
    const end = Date.now() + milliseconds;
    do {
        const value = await check();
        if (value) return value;
        await sleep(250);
    } while (Date.now() < end);
    throw new Error('Timed out waiting for ' + description);
}

async function targets() {
    const response = await fetch('http://127.0.0.1:' + port + '/json/list', { signal: AbortSignal.timeout(2000) });
    return response.json();
}

async function connect(select = t => t.url.startsWith('https://sportswave.local/'), timeout = 60_000) {
    const target = await waitFor(async () => {
        try { return (await targets()).find(select); } catch { return null; }
    }, timeout, 'the selected WebView2 target');
    const ws = new WebSocket(target.webSocketDebuggerUrl);
    const pending = new Map(), handlers = new Map();
    let seq = 0;
    await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = () => reject(Error('WebView2 debugger connection failed')); });
    ws.onmessage = e => {
        const message = JSON.parse(e.data);
        const handler = handlers.get(message.method);
        if (handler) handler(message.params);
        const request = pending.get(message.id);
        if (!request) return;
        pending.delete(message.id);
        clearTimeout(request.timer);
        if (message.error) request.reject(Error(message.error.message));
        else request.resolve(message.result);
    };
    function send(method, params = {}, sessionId) {
        return new Promise((resolve, reject) => {
            const id = ++seq;
            const timer = setTimeout(() => { pending.delete(id); reject(Error(method + ' timed out')); }, 30_000);
            pending.set(id, { resolve, reject, timer });
            ws.send(JSON.stringify({ id, method, params, sessionId }));
        });
    }
    async function evaluate(expression) {
        const data = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true, userGesture: true });
        if (data.exceptionDetails) throw Error(data.exceptionDetails.exception?.description || data.exceptionDetails.text);
        return data.result.value;
    }
    return { send, evaluate, targetId: target.id, on: (method, handler) => handlers.set(method, handler), close: () => ws.close() };
}

async function testApp(cdp, fixture, seeded, processId) {
    const { evaluate, send } = cdp;
    result.webview = (await send('Browser.getVersion')).product;
    await waitFor(() => evaluate("typeof channels !== 'undefined' && channels.some(c => c.id === 'sample-hls')"), 20_000, 'bundled channel initialization');
    assert.equal(await evaluate('document.title'), 'SportsWave');
    if (seeded) {
        const loaded = await evaluate("call('load')");
        assert.equal(loaded.sources[0].id, fixtureId);
    } else {
        // Attach mode leaves the user's persisted catalog intact.
        await evaluate(`adopt(${JSON.stringify(fixture)}); render()`);
    }
    const search = text => evaluate(`$('search').value = ${JSON.stringify(text)}; $('search').dispatchEvent(new Event('input'))`);
    const clickTab = name => evaluate(`document.querySelector('[data-tab="${name}"]').click()`);
    const cards = () => evaluate("document.querySelectorAll('article.card').length");
    await clickTab('schedule');
    await search(title);
    assert.equal(await cards(), 1);
    await evaluate("document.querySelector('article.card .save').click()");
    await clickTab('saved');
    assert.equal(await cards(), 1);
    // Remove only the fixture from the saved list before ending the check.
    await evaluate("document.querySelector('article.card .save').click()");
    await clickTab('live');
    assert.equal(await cards(), 1);
    await clickTab('channels');
    assert.equal(await cards(), 1);
    await search('');
    result.catalog = await evaluate(`({
        bundled: bundled.length, directContinuous: bundled.filter(c => c.continuous && c.url).length,
        channelRows: document.querySelectorAll('article.card').length
    })`);
    assert.ok(result.catalog.bundled >= 9 && result.catalog.directContinuous >= 7);
    assert.ok(result.catalog.channelRows >= result.catalog.bundled + 1);
    result.beinWatchPages = await evaluate(`Array.from(beinWatchPages.values()).map(page => {
        const card = Array.from(document.querySelectorAll('article.card')).find(row =>
            row.querySelector('strong')?.textContent === page.name && row.querySelector('.meta')?.textContent === 'Multi-sport · ' + page.provider);
        return { id: page.id, name: page.name, provider: page.provider, action: card?.querySelector('button')?.textContent };
    })`);
    assert.ok(result.beinWatchPages.length > 0);
    assert.ok(result.beinWatchPages.every(page => page.action === 'Watch in app'));
    const unknown = await evaluate("call('openBeinWebChannel', {key:'https://example.invalid/'}).then(() => '', error => error.message)");
    assert.match(unknown, /Unknown beIN watch page/);
    const overlayTools = { guide: cdp, targets, connect, waitFor, processId };
    result.providerPlayer = await verifyProviderPlayer(overlayTools);
    result.viprowSourceSelection = await verifyViprowPlayer(overlayTools, fixture.events[1]);
    await search('');
    await search(title);
    await clickTab('schedule');
    await evaluate("Array.from(document.querySelectorAll('article.card button')).find(b => b.textContent === 'Watch').click()");
    assert.equal(await evaluate("$('player').open && $('playing').textContent"), title);
    const readVideo = () => evaluate(`({
        width: $('video').videoWidth, height: $('video').videoHeight, time: $('video').currentTime,
        frames: $('video').getVideoPlaybackQuality().totalVideoFrames, status: $('playerstatus').textContent,
        ready: $('video').readyState, mediaError: $('video').error?.code || 0, nativeHls: $('video').canPlayType('application/vnd.apple.mpegurl')
    })`);
    async function advancingVideo(timeout) {
        const before = await waitFor(async () => {
            const v = await readVideo();
            return v.width && v.frames && v.time > 0.1 && v;
        }, timeout, 'decoded video; player status is recorded in the test report');
        const after = await waitFor(async () => {
            const v = await readVideo();
            return v.time > before.time + 1 && v.frames > before.frames && v;
        }, 6000, 'advancing decoded frames');
        return { before, after };
    }
    try { result.fixture = await advancingVideo(25_000); }
    finally { result.lastFixtureState = await readVideo(); }
    assert.equal(result.fixture.after.width, 160);
    assert.equal(result.fixture.after.height, 90);
    result.fullscreen = await evaluate("$('video').requestFullscreen().then(() => document.fullscreenElement === $('video'))");
    assert.equal(result.fullscreen, true);
    await evaluate("document.exitFullscreen()");
    const screenshot = await send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(artifacts, 'windows-native.png'), Buffer.from(screenshot.data, 'base64'));
    await evaluate("$('close').click()");
    await waitFor(() => evaluate("!$('player').open && playback === null"), 5000, 'player cleanup');
    // Render a real round from the EXE's embedded publisher catalog even when the external
    // schedules are empty. Pin only this check's clock so it also runs after the tournament.
    await waitFor(() => evaluate("typeof coverageRules !== 'undefined' && coverageRules.some(r => r.id === 'mauritius-open-2026')"),
        12_000, 'the bundled Mauritius Open coverage rules');
    try {
        result.officialCoverage = await evaluate(`(() => {
            const saved = { now: Date.now, events, imported, vipLive, sections: new Map(vipSections),
                date: $('date').value, search: $('search').value, sport: $('sport').value };
            window.restoreNativeCoverageCheck = () => {
                Date.now = saved.now;
                events = saved.events; imported = saved.imported; vipLive = saved.vipLive;
                vipSections.clear(); for (const [key, rows] of saved.sections) vipSections.set(key, rows);
                $('date').value = saved.date; $('search').value = saved.search; $('sport').value = saved.sport;
                render(); delete window.restoreNativeCoverageCheck;
            };
            Date.now = () => Date.parse('2026-12-10T10:00:00Z');
            events = []; imported = []; vipLive = []; vipSections.clear();
            $('date').value = localDay(Date.now()); $('search').value = 'Mauritius Open'; $('sport').value = 'All sports';
            render();
            const cards = [...document.querySelectorAll('article.card')];
            return { asOf: new Date(Date.now()).toISOString(), externalFixtures: events.length + vipLive.length + vipSections.size,
                count: cards.length, title: cards[0]?.querySelector('.team')?.textContent,
                actions: [...(cards[0]?.querySelectorAll('.actions button:not(.save)') || [])].map(b => b.textContent) };
        })()`);
        assert.equal(result.officialCoverage.count, 1);
        assert.match(result.officialCoverage.title, /AfrAsia Bank Mauritius Open.*Round 1/);
        assert.ok(result.officialCoverage.actions.some(label => label.includes('Golf Channel US') && label.includes('TV provider sign-in')));
        assert.ok(result.officialCoverage.actions.some(label => label.includes('DP World Tour') && label.includes('TV guide')));
        const shot = await send('Page.captureScreenshot', { format: 'png' });
        fs.writeFileSync(path.join(artifacts, 'windows-native-official-guide.png'), Buffer.from(shot.data, 'base64'));
    } finally { await evaluate('window.restoreNativeCoverageCheck?.()'); }
    result.packagedPlaybackPassed = true;
    console.log('PASS: native WebView2, schedule, saved, live, channels, HLS video frames, fullscreen, player close.');

    // Published services can be offline or geoblocked. Record their independent observations.
    await clickTab('channels');
    const published = await evaluate("Array.from(beinWatchPages.values(), page => ({id:page.id, name:page.name}))");
    result.beinPlayback = [];
    for (const channel of published) {
        if (channel.id === 'freeshot-bein-1') {
            result.beinPlayback.push({ ...channel, ...result.providerPlayer.live });
            continue;
        }
        await search(channel.name);
        const button = `Array.from(document.querySelectorAll('article.card')).find(card =>
            card.querySelector('strong')?.textContent === ${JSON.stringify(channel.name)})?.querySelector('button')`;
        const timeout = channel.id === 'freeshot-bein-news' ? 60_000 : 20_000;
        result.beinPlayback.push({ ...channel, ...await observeProvider(overlayTools, button, { timeout }) });
    }
    const sources = await evaluate("channels.filter(c => c.continuous && c.url).map(c => ({id: c.id, name: c.name}))");
    result.upstreamPlayback = [];
    for (const source of sources) {
        await search(source.name);
        try {
            await evaluate(`Array.from(document.querySelectorAll('article.card')).find(c => c.querySelector('strong')?.textContent === ${JSON.stringify(source.name)}).querySelector('button').click()`);
            result.upstreamPlayback.push({ ...source, ...await advancingVideo(12_000) });
        } catch (err) {
            const observation = { ...source, error: err.message, state: await readVideo() };
            if (source.id === 'bein-xtra-us') {
                const manual = await evaluate("$('player').open && !$('officialplayer').hidden");
                observation.officialViewer = await observeProvider(overlayTools, "$('officialplayer')", { existing: !manual });
                observation.officialViewer.openedFrom = manual ? 'Official player control' : 'Automatic fallback';
            }
            result.upstreamPlayback.push(observation);
        } finally {
            await evaluate("call('closeWebPlayer')").catch(() => {});
            await evaluate("if ($('player').open) $('close').click()");
            await waitFor(() => evaluate('playback === null'), 5000, 'upstream player cleanup');
        }
    }
    await search('');
    await clickTab('schedule');
    try {
        await waitFor(() => evaluate('!vipBusy && !loadingDay'), 70_000, 'today’s live guide');
        result.guide = await evaluate(`(() => {
            const day = $('date').value;
            const rows = unifiedGuide(events, [...vipLive, ...[...vipSections.values()].flat()], imported, day);
            const linked = rows.filter(e => e.page);
            const example = linked.find(e => e.live && e.id.startsWith('espn:')) || linked.find(e => e.id.startsWith('espn:')) || linked[0];
            return { day, espnFixtures: events.length, liveIndexRows: vipLive.length, datedEventLinks: linked.length,
                espnStatus: scheduleNote, viprowStatus: vipNote,
                example: example ? { title: [example.home, example.away].filter(Boolean).join(' v '), path: example.page } : null };
        })()`);
        if (result.guide.example) {
            await clickTab('live');
            const viprowButtons = "Array.from(document.querySelectorAll('article.card .actions button')).filter(b => /VIPRow/.test(b.textContent))";
            if (!await evaluate(`${viprowButtons}.length`)) await clickTab('schedule');
            const count = Math.min(3, await evaluate(`${viprowButtons}.length`));
            result.viprowPlayers = [];
            for (let i = 0; i < count; i++) {
                const observation = await observeProvider(overlayTools, `${viprowButtons}[${i}]`, { viprow: true });
                result.viprowPlayers.push(observation);
                if (observation.tried?.length && observation.progressed) break;
            }
            const url = 'https://www.viprow.lc' + result.guide.example.path;
            const response = await fetch(url, { redirect: 'manual', signal: AbortSignal.timeout(10_000) });
            result.guide.example.httpStatus = response.status;
            await response.body?.cancel();
        }
    } catch (err) { result.guideError = err.message; }
}

async function main() {
    fs.mkdirSync(artifacts, { recursive: true });
    if (process.platform !== 'win32') throw Error('This test runs against a Windows WebView2 application.');
    const appData = path.join(process.env.LOCALAPPDATA, 'SportsWave', 'Desktop');
    const mediaDir = path.join(appData, 'ui-0.1.0', fixtureId);
    const catalogFile = path.join(appData, 'catalog.json');
    const fixture = {
        sources: [{ id: fixtureId, name: title, sport: 'Other', mime: 'application/x-mpegURL',
            url: 'https://sportswave.local/' + fixtureId + '/fixture.m3u8' }],
        events: [{ id: fixtureId, sourceId: fixtureId, sport: 'Other', home: title, away: 'Fixture', live: true,
            startUtc: new Date().toISOString() }, { id: fixtureId + '-options', sport: 'Basketball', home: 'Provider option fixture',
            page: '/australia-nbl/illawarra-hawks-vs-tasmania-jackjumpers-online-stream', startUtc: new Date().toISOString() }]
    };
    let app, cdp, seeded = false;
    try {
        fs.mkdirSync(mediaDir, { recursive: true });
        fs.copyFileSync(path.join(__dirname, 'fixture.ts'), path.join(mediaDir, 'fixture.ts'));
        fs.writeFileSync(path.join(mediaDir, 'fixture.m3u8'), '#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:15\n#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:15.0,\nfixture.ts\n#EXT-X-ENDLIST\n');
        if (process.argv[2]) {
            const exe = path.resolve(process.argv[2]);
            result.exeSha256 = crypto.createHash('sha256').update(fs.readFileSync(exe)).digest('hex');
            // A fresh runner can exercise the real native catalog load. Preserve any existing catalog.
            if (!fs.existsSync(catalogFile)) {
                fs.writeFileSync(catalogFile, JSON.stringify(fixture), { flag: 'wx' });
                seeded = true;
            }
            app = spawn(exe, [], { env: { ...process.env, WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS: '--remote-debugging-port=' + port } });
            app.on('error', err => { result.launchError = err.message; });
        }
        cdp = await connect();
        result.seededNativeCatalog = seeded;
        await testApp(cdp, fixture, seeded, app?.pid);
    } finally {
        cdp?.close();
        app?.kill();
        if (seeded) fs.unlinkSync(catalogFile);
        fs.rmSync(mediaDir, { recursive: true, force: true });
    }
}
main().catch(err => {
    result.error = err.message;
    console.error(err);
    process.exitCode = 1;
}).finally(() => {
    fs.writeFileSync(path.join(artifacts, 'windows-native-test.json'), JSON.stringify(result, null, 2));
    console.log(JSON.stringify(result, null, 2));
});
