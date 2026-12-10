const { chromium } = require(process.env.PLAYWRIGHT_MODULE || 'playwright-core');
const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const webChannels = JSON.parse(fs.readFileSync(path.resolve(__dirname, '../../app/src/main/assets/bein-web-channels.json'), 'utf8'));

(async () => {
    const browser = await chromium.launch({ headless: true, executablePath: process.env.CHROMIUM_PATH });
    try {
        const page = await browser.newPage({ viewport: { width: 1200, height: 850 }, timezoneId: 'UTC' });
        await page.clock.setFixedTime(new Date('2026-11-05T14:00:00Z'));
        const errors = [];
        page.on('pageerror', e => errors.push(e.message));
        await page.route('https://sportswave.local/**', route => {
            const f = new URL(route.request().url()).pathname.slice(1) || 'index.html';
            const file = ['official-coverage.json', 'bein-web-channels.json'].includes(f)
                ? path.resolve(__dirname, '../../app/src/main/assets', f)
                : path.resolve(__dirname, '../ui', f);
            return route.fulfill({ path: file, contentType: {
                '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json'
            }[path.extname(f)] });
        });
        await page.addInitScript(() => {
            const listeners = [];
            const day = new Date().toISOString().slice(0, 10);
            const kickoff = day + 'T14:00:00Z';
            const section = '<a href="/sports-basketball-online">Basketball</a>';
            const listing = '<summary class="event-summary"><a href="/nba/beta-vs-alpha-online-stream" title="Beta v Alpha"><time content="' + kickoff + '"></time></a></summary>';
            const url = 'https://media.example.com/league.m3u8';
            window.openedEvents = [];
            window.chrome = { webview: {
                addEventListener: (_, fn) => listeners.push(fn),
                postMessage: m => {
                    let result, delay = 5;
                    if (m.action === 'schedule') {
                        if (window.failScores) {
                            setTimeout(() => listeners.forEach(fn => fn({ data: { id: m.id, error: 'Score provider offline' } })), 5);
                            return;
                        }
                        delay = m.date === '2026-11-01' ? 100 : 5;
                        const game = {
                            id: '1', date: m.date + 'T14:00:00Z', status: { type: { state: 'in', shortDetail: 'LIVE' } },
                            competitors: [{ team: { displayName: 'Alpha' }, score: '2' }, { team: { displayName: 'Beta' }, score: '1' }]
                        };
                        result = { feeds: [{ route: 'basketball/nba', sport: 'Basketball', events: [{ id: '1', competitions: [game] }] }],
                            errors: [], fetchedAt: new Date().toISOString() };
                    } else if (m.action === 'viprowListings') {
                        result = section + listing + '<summary class="event-summary"><a href="//unrelated.example/stream" title="Bad"><time content="' + kickoff + '"></time></a></summary>';
                    } else if (m.action === 'openViprowEvent') {
                        window.openedEvents.push(m.path);
                    } else if (m.action === 'openBeinWebChannel') {
                        window.openedChannelPage = m;
                    } else if (m.action === 'openOfficialCoverage') {
                        window.openedCoverage = m.key;
                    } else if (m.action === 'import') {
                        result = {
                            sources: [
                                { id: 'primary', name: 'Test source', sport: 'Basketball', url },
                                { id: 'backup', name: 'Second source', sport: 'Basketball', url: url + '?backup' }
                            ],
                            events: [{ id: 'catalog-1', sport: 'Basketball', home: 'Alpha', away: 'Beta', startUtc: kickoff,
                                sourceId: 'primary', broadcasts: [{ sourceId: 'backup' }] }]
                        };
                    }
                    setTimeout(() => listeners.forEach(fn => fn({ data: { id: m.id, result } })), delay);
                }
            } };
        });
        await page.goto('https://sportswave.local/');
        await page.waitForFunction(() => !loadingDay && !vipBusy && channels.length && events.length);
        await page.getByText('Alpha', { exact: true }).waitFor();
        await page.getByRole('button', { name: 'Open VIPRow event' }).click();
        assert.deepEqual(await page.evaluate(() => window.openedEvents), ['/nba/beta-vs-alpha-online-stream']);
        const routing = await page.evaluate(() => {
            const route = broadcasts => linkedChannels({ sourceIds: ['redbull-live'], broadcasts }, channels, beinWatchPages).map(c => c.name);
            return {
                listed: route([{ provider: 'beIN', channelName: 'beIN SPORTS 1' }, { provider: 'beIN', channelName: 'beIN SPORTS News' }]),
                different: route([
                    { provider: 'beIN', channelName: 'beIN SPORTS XTRA 1' }, { provider: 'beIN', channelName: 'beIN SPORTS 1 English' },
                    { provider: 'beIN France', channelName: 'beIN SPORTS 1' }, { provider: 'beIN US', channelName: 'beIN SPORTS 1' },
                    { provider: 'beIN', channelName: 'beIN SPORTS 1', sourceId: 'unrelated-channel' }
                ])
            };
        });
        assert.ok(routing.listed.includes('beIN SPORTS 1 Arabia') && routing.listed.includes('beIN SPORTS News Arabia'));
        assert.ok(routing.listed.includes('Red Bull TV (Europe / MENA)'));
        assert.deepEqual(routing.different, ['Red Bull TV (Europe / MENA)']);
        const guards = await page.evaluate(() => {
            const match = { sport: 'Football', startUtc: $('date').value + 'T14:00:00Z', home: 'Alpha', away: 'Beta' };
            const fixtures = unifiedGuide([{ ...match, id: 'first-team' }], [
                { ...match, id: 'youth', competition: 'U-19' }, { ...match, id: 'women', competition: "Women's League" }
            ], [], $('date').value);
            const stopped = normalize({ feeds: [{ sport: 'Football', events: [{ id: 's', name: 'Suspended',
                date: match.startUtc, status: { type: { state: 'in', name: 'STATUS_SUSPENDED' } } }] }] }, $('date').value);
            return [fixtures.length, stopped[0].live];
        });
        assert.deepEqual(guards, [3, false]);
        assert.equal(await page.locator('.card').count(), 1);
        await page.locator('.save').click();
        await page.locator('[data-tab=saved]').click();
        assert.equal(await page.locator('.card').count(), 1);
        await page.locator('[data-tab=live]').click();
        await page.getByText('Alpha', { exact: true }).waitFor();
        await page.locator('[data-tab=channels]').click();
        assert.equal(await page.locator('.card').count(), 9 + webChannels.length);
        assert.ok(webChannels.length, 'Expected at least one verified beIN watch page');
        for (const channel of webChannels) {
            const row = page.locator('article.card').filter({ has: page.getByText(channel.label, { exact: true }) })
                .filter({ has: page.getByText('Multi-sport · ' + channel.provider, { exact: true }) });
            await row.getByRole('button', { name: 'Open in browser' }).click();
            const message = await page.evaluate(() => window.openedChannelPage);
            assert.equal(message.key, channel.id);
            assert.deepEqual(Object.keys(message).sort(), ['action', 'id', 'key']);
            assert.equal(await page.locator('#player').isVisible(), false);
        }
        await page.locator('#sport').selectOption('Football');
        assert.equal(await page.locator('.card').count(), 8 + webChannels.length);
        await page.locator('#sport').selectOption('All sports');
        await page.locator('#import').click();
        await page.getByText('Test source', { exact: true }).waitFor();
        await page.locator('#search').fill('Bahrain');
        assert.equal(await page.locator('.card').count(), 2);
        fs.mkdirSync('artifacts', { recursive: true });
        await page.screenshot({ path: 'artifacts/windows-ui.png' });
        await page.locator('#search').fill('');
        await page.locator('[data-tab=schedule]').click();
        assert.equal(await page.locator('.card').count(), 1);

        // Force failures only on the first exact broadcast and ensure Close cancels retries.
        await page.evaluate(() => {
            window.attempts = [];
            window.Hls = class {
                static isSupported() { return true; }
                static Events = { MANIFEST_PARSED: 'parsed', ERROR: 'error' };
                events = {};
                on(name, fn) { this.events[name] = fn; }
                loadSource(url) { this.url = url; window.attempts.push(url); }
                attachMedia() {
                    if (!this.url.endsWith('?backup')) setTimeout(() => this.events.error(null, { fatal: true, details: 'network' }), 5);
                }
                destroy() {}
            };
        });
        await page.getByRole('button', { name: 'Watch', exact: true }).click();
        await page.waitForFunction(() => window.attempts.length === 3);
        assert.match(await page.locator('#playing').textContent(), /Second source/);
        await page.locator('#close').click();
        await page.waitForFunction(() => playback === null);
        await page.evaluate(() => {
            for (const date of ['2026-11-01', '2026-11-02']) {
                $('date').value = date; $('date').dispatchEvent(new Event('change'));
            }
        });
        await page.waitForTimeout(200);
        assert.equal(await page.evaluate(() => events[0].startUtc), '2026-11-02T14:00:00Z');
        await page.evaluate(() => { window.failScores = true; return refresh(); });
        assert.deepEqual(await page.evaluate(() => [events.length, events[0].live, events[0].status.startsWith('Last score update ')]), [1, false, true]);
        await page.evaluate(() => { $('date').value = '2026-11-03'; return refresh(); });
        assert.equal(await page.evaluate(() => events.length), 0);
        // A missing VIPRow listing must still leave a dated official way to find the round.
        await page.clock.setFixedTime(new Date('2026-12-10T10:45:00Z'));
        await page.locator('#date').fill('2026-12-10');
        await page.getByRole('button', { name: /Golf Channel US.*Round 1/ }).click();
        assert.equal(await page.evaluate(() => window.openedCoverage), 'mauritius-2026-us-r1');
        await page.getByRole('button', { name: /TV guide by country/ }).click();
        assert.equal(await page.evaluate(() => window.openedCoverage), 'mauritius-2026-tv-guide');
        assert.deepEqual(errors, []);
        console.log('PASS: merged ESPN, VIPRow and catalog event, date races, live, saved, channels, import, search and exact-source failover.');
    } finally { await browser.close(); }
})().catch(err => { console.error(err); process.exitCode = 1; });
