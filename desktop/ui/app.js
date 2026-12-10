'use strict';
const $ = id => document.getElementById(id);
const pending = new Map();
let seq = 0, tab = 'schedule', events = [], channels = [], imported = [], bundled = [];
let coverageRules = [];
const beinWatchPages = new Map();
const beinGroup = 'beIN sports channels';
let generation = 0, loadingDay = '', eventsDay = '', scheduleNote = '', vipNote = '', vipBusy = false;
const vipSections = new Map(), failedSections = new Set();
let vipLive = [], vipPaths = [], lastSections = 0;
const saved = new Set(JSON.parse(localStorage.getItem('saved') || '[]'));

function call(action, extra = {}) {
    return new Promise((resolve, reject) => {
        const id = ++seq;
        pending.set(id, { resolve, reject });
        window.chrome.webview.postMessage({ id, action, ...extra });
    });
}
window.chrome.webview.addEventListener('message', e => {
    const reply = pending.get(e.data.id);
    if (!reply) return;
    pending.delete(e.data.id);
    if (e.data.error) reply.reject(new Error(e.data.error));
    else reply.resolve(e.data.result);
});
function el(tag, cls, text) {
    const n = document.createElement(tag);
    if (cls) n.className = cls;
    if (text !== undefined) n.textContent = text;
    return n;
}
function adopt(c) {
    const all = [...bundled, ...(Array.isArray(c) ? c : c?.sources || []), ...beinWatchPages.values()];
    channels = [...new Map(all.map(source => [source.id || source.url, source])).values()];
    imported = Array.isArray(c?.events) ? c.events : [];
}
function refreshNotice() {
    $('notice').textContent = tab === 'channels' ? '' : [scheduleNote, vipNote].filter(Boolean).join(' · ');
}
async function refresh() {
    const day = $('date').value;
    if (loadingDay === day || !day) return;
    const g = ++generation;
    loadingDay = day;
    const previous = eventsDay === day ? events : [];
    if (eventsDay !== day) events = [];
    eventsDay = day;
    function lastKnown(event) {
        const last = new Date(event.updatedAt).toLocaleTimeString();
        return { ...event, live: false, scoreState: 'stale', status: 'Last score update ' + last };
    }
    $('refresh').disabled = true;
    scheduleNote = 'Fetching scores…';
    render();
    try {
        const data = await call('schedule', { date: day });
        if (g !== generation) return;
        events = normalize(data, day);
        const freshIds = new Set(events.map(event => event.id));
        const retained = previous.filter(event => data.errors.includes(event.route) && !freshIds.has(event.id));
        events.push(...retained.map(lastKnown));
        scheduleNote = data.errors.length ? 'Score feeds unavailable: ' + data.errors.join(', ')
            : 'Scores updated ' + new Date(data.fetchedAt).toLocaleTimeString();
    } catch (err) {
        if (g === generation) {
            events = previous.map(lastKnown);
            scheduleNote = 'Score update failed: ' + err.message;
        }
    } finally {
        if (g === generation) {
            loadingDay = '';
            $('refresh').disabled = false;
            render();
        }
    }
}

async function refreshViprow(force = false) {
    if (vipBusy) return;
    vipBusy = true;
    const failures = [];
    try {
        const index = viprowListings(await call('viprowListings', { path: '/sports-live-now' }), '/sports-live-now');
        vipLive = index.events;
        vipPaths = index.sections;
    } catch {
        vipLive = []; // A previous live-now response cannot establish the current live state.
        failures.push('live index');
    }
    try {
        if (vipPaths.length && (force || Date.now() - lastSections > 10 * 60_000)) {
            lastSections = Date.now();
            const queue = [...vipPaths];
            await Promise.all(Array.from({ length: Math.min(4, queue.length) }, async () => {
                while (queue.length) {
                    const path = queue.shift();
                    try {
                        const page = viprowListings(await call('viprowListings', { path }), path);
                        vipSections.set(path, page.events);
                        failedSections.delete(path.slice(8, -7));
                    } catch {
                        failedSections.add(path.slice(8, -7));
                        vipSections.delete(path);
                    }
                }
            }));
        }
        failures.push(...failedSections);
        vipNote = failures.length ? 'VIPRow unavailable: ' + failures.join(', ') : '';
    } finally {
        vipBusy = false;
        render();
    }
}
function save(e) {
    if (e.relatedIds.some(id => saved.has(id))) e.relatedIds.forEach(id => saved.delete(id));
    else saved.add(e.id);
    localStorage.setItem('saved', JSON.stringify([...saved]));
    render();
}
function filtered(rows) {
    const q = $('search').value.trim().toLowerCase(), sport = $('sport').value;
    return rows.filter(e => (sport === 'All sports' || e.sport === sport || (tab === 'channels' && e.sport === 'Multi-sport')) &&
        [e.name, e.home, e.away, e.sport, e.competition, e.provider].join(' ').toLowerCase().includes(q));
}
function openExternal(action, args = {}) {
    return call(action, args).catch(err => { $('notice').textContent = err.message; });
}
function isBroadcasterPage(channel) {
    return channel.id === 'bein-xtra-us' && channel.broadcasterPage === true;
}
function channelAction(channel, showProvider = false) {
    if (beinWatchPages.get(channel.id) === channel) {
        const label = showProvider ? 'Watch ' + channel.name + ' on ' + channel.provider : 'Watch in app';
        return button(label, () => openExternal('openBeinWebChannel', { key: channel.id }));
    }
    if (isBroadcasterPage(channel)) return button('Watch in app', () => play(channel));
    return null;
}
function button(text, action) {
    const b = el('button', '', text);
    b.onclick = action;
    return b;
}
function render() {
    const root = $('content');
    root.replaceChildren();
    const isChannels = tab === 'channels';
    $('date').hidden = isChannels;
    $('title').textContent = { schedule: 'The schedule', live: 'Live, as it happens', channels: 'Your channels', saved: 'Your saved events' }[tab];
    const sections = [...vipSections.values()].flat();
    // Keep the category's sport and the live index's status when both publish the same event.
    const listings = new Map([...sections, ...vipLive].map(event => [event.id, event]));
    for (const event of sections) if (listings.get(event.id).live) listings.get(event.id).sport = event.sport;
    const day = $('date').value;
    const baseRows = unifiedGuide(events, [...listings.values()], imported, day);
    const guide = officialCoverageGuide(baseRows, day, coverageRules);
    const select = $('sport');
    const sports = new Set([...guide, ...channels].map(row => row.sport).filter(Boolean));
    for (const opt of select.options) sports.delete(opt.value);
    for (const sport of [...sports].sort()) select.add(new Option(sport, sport));
    const now = Date.now();
    const rows = filtered(isChannels ? channels : guide.filter(e => {
        if (tab === 'live') return e.live || (e.scheduledCoverage && Date.parse(e.startUtc) <= now && now < Date.parse(e.endUtc));
        if (tab === 'saved') return e.relatedIds.some(id => saved.has(id));
        return true;
    }));
    refreshNotice();
    if (isChannels) {
        const groups = new Map([[beinGroup, []]]);
        for (const c of rows) {
            const group = c.demo ? 'Playback samples' : c.catalogCategory || 'Channels';
            if (!groups.has(group)) groups.set(group, []);
            groups.get(group).push(c);
        }
        for (const [group, entries] of groups) {
            if (!entries.length) continue;
            root.append(el('h2', '', group));
            for (const c of entries.sort((a, b) => a.name.localeCompare(b.name, undefined, { numeric: true }))) {
                const row = el('article', 'card'), body = el('div', 'details');
                body.append(el('div', 'meta', [c.sport, c.provider].filter(Boolean).join(' · ')), el('strong', '', c.name));
                row.append(body, channelAction(c) || button('Watch', () => play(c)));
                root.append(row);
            }
        }
    } else {
        for (const e of rows) {
            const row = el('article', 'card'), time = el('div', 'time', new Date(e.startUtc).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }));
            if (e.live) time.append(el('div', 'live', '● LIVE'));
            const body = el('div', 'details');
            body.append(el('div', 'meta', [e.sport, e.competition].filter(Boolean).join(' · ')));
            for (const t of (e.teams?.length ? e.teams : [{ name: e.home }, { name: e.away }]).filter(t => t.name)) {
                const line = el('div', 'team');
                if (t.logo && /^https:\/\//.test(t.logo)) {
                    const img = el('img');
                    img.src = t.logo; img.alt = ''; img.onerror = () => img.remove(); line.append(img);
                }
                line.append(el('span', '', t.name));
                if (t.score != null) line.append(el('span', 'score', String(t.score)));
                body.append(line);
            }
            body.append(el('div', 'muted', e.status || ''));
            const actions = el('div', 'actions'), star = button(e.relatedIds.some(id => saved.has(id)) ? '♥' : '♡', () => save(e));
            star.className = 'save'; star.title = 'Save event'; actions.append(star);
            const linked = linkedChannels(e, channels, beinWatchPages);
            const direct = [];
            const browserActions = [];
            for (const channel of linked) {
                const action = channelAction(channel, true);
                if (action) browserActions.push(action);
                else direct.push(channel);
            }
            const official = officialCoverageLinks(e, coverageRules);
            for (const link of official) {
                actions.append(button(link.label + ' ↗', () => openExternal('openOfficialCoverage', { key: link.id })));
            }
            if (direct.length) actions.append(button('Watch', () => play(direct[0], direct.slice(1))));
            actions.append(...browserActions);
            const pages = e.pages || (e.page ? [e.page] : []);
            pages.forEach((path, index) => {
                const label = pages.length > 1 ? 'VIPRow option ' + (index + 1) : 'Watch VIPRow event';
                actions.append(button(label, () => openExternal('openViprowEvent', { path })));
            });
            if (!linked.length && !e.page && !official.length) actions.append(el('span', 'badge', 'No linked broadcast'));
            row.append(time, body, actions); root.append(row);
        }
    }
    if (!rows.length) root.append(el('div', 'empty', isChannels ? 'No channels for these filters.' : 'No events for these filters. Try another date or sport.'));
}

let hls = null, playback = null, attempt = 0, watchdog = null, reconnect = null;
function detachPlayer() {
    ++attempt;
    clearInterval(watchdog);
    clearTimeout(reconnect);
    hls?.destroy();
    hls = null;
    const v = $('video');
    v.onplaying = v.onerror = v.ontimeupdate = v.onended = null;
    v.onwaiting = v.onpause = v.onseeking = null;
    v.pause();
    v.removeAttribute('src');
    v.load();
}
function play(channel, alternatives = []) {
    playback = { choices: [channel, ...alternatives], index: 0, retried: false };
    if (!$('player').open) $('player').showModal();
    connectPlayer();
}
function connectPlayer() {
    detachPlayer();
    const token = attempt, v = $('video'), c = playback.choices[playback.index];
    let failed = false, needsGesture = false, started = false, lastTime = 0, lastAdvance = Date.now(), stableSince = 0;
    $('playing').textContent = c.name;
    $('officialplayer').hidden = !isBroadcasterPage(c);
    $('playerstatus').textContent = playback.retried ? 'Reconnecting to ' + c.name + '…' : 'Connecting to ' + c.name + '…';
    function fail(reason) {
        if (failed || attempt !== token) return;
        failed = true;
        detachPlayer();
        if (!playback.retried) {
            playback.retried = true;
            $('playerstatus').textContent = 'Stream interrupted. Reconnecting…';
            reconnect = setTimeout(connectPlayer, 1200);
        } else if (playback.index + 1 < playback.choices.length) {
            ++playback.index; playback.retried = false; connectPlayer();
        } else if (isBroadcasterPage(c)) {
            openOfficialPlayer();
        } else {
            $('playerstatus').textContent = 'Stream unavailable (' + reason + '). Retry playback to reconnect.';
        }
    }
    function start() {
        if (token !== attempt) return;
        v.play().catch(err => {
            if (token !== attempt) return;
            if (err.name === 'NotAllowedError') { needsGesture = true; $('playerstatus').textContent = 'Press Play on the video to start.'; }
            else if (err.name !== 'AbortError') fail('media playback failed');
        });
    }
    v.onplaying = () => {
        if (token !== attempt) return;
        started = true; needsGesture = false; stableSince = lastAdvance = Date.now();
        $('playerstatus').textContent = 'Playing · ' + c.name;
    };
    v.ontimeupdate = () => {
        if (token !== attempt || v.currentTime === lastTime) return;
        lastTime = v.currentTime;
        lastAdvance = Date.now();
        if (stableSince && lastAdvance - stableSince >= 60_000) playback.retried = false;
    };
    v.onwaiting = v.onpause = v.onseeking = () => { stableSince = 0; };
    v.onerror = () => { if (v.error) fail('media error'); };
    v.onended = () => { if (c.continuous) fail('channel ended'); };
    if (!/^https:\/\//i.test(c.url || '')) { fail('unsupported media URL'); return; }
    // XTRA's CDN serves a normal media element directly. Its manifest does not allow
    // cross-origin JavaScript fetches, so leave crossorigin unset and use the native player.
    if (!isBroadcasterPage(c) && (/m3u8/i.test(c.url) || /mpegurl/i.test(c.mime || '')) && Hls.isSupported()) {
        hls = new Hls();
        hls.on(Hls.Events.MANIFEST_PARSED, start);
        hls.on(Hls.Events.ERROR, (_, data) => { if (data.fatal) fail(data.details); });
        hls.loadSource(c.url);
        hls.attachMedia(v);
    } else { v.src = c.url; start(); }
    watchdog = setInterval(() => {
        if (needsGesture || (started && v.paused) || v.seeking || v.ended) lastAdvance = Date.now();
        else if (Date.now() - lastAdvance > 25_000) fail('no media progress');
    }, 2000);
}

$('video').ondblclick = () => document.fullscreenElement ? document.exitFullscreen() : $('video').requestFullscreen();
function openOfficialPlayer() {
    $('player').close();
    return openExternal('openBeinXtra');
}
$('officialplayer').onclick = openOfficialPlayer;
$('close').onclick = () => $('player').close();
$('player').onclose = () => { detachPlayer(); playback = null; };
$('retry').onclick = () => { if (playback) play(playback.choices[0], playback.choices.slice(1)); };
document.querySelectorAll('[data-tab]').forEach(b => b.onclick = () => {
    tab = b.dataset.tab;
    document.querySelectorAll('[data-tab]').forEach(n => n.classList.toggle('selected', n === b));
    render();
});
$('refresh').onclick = () => { refresh(); refreshViprow(true); };
$('date').onchange = refresh;
$('sport').onchange = render;
$('search').oninput = render;
$('import').onclick = async () => {
    try {
        const c = await call('import');
        if (c) { adopt(c); render(); $('notice').textContent = 'Catalog imported.'; }
    } catch (err) { $('notice').textContent = err.message; }
};
$('date').value = localDay(Date.now());
fetch('official-coverage.json').then(r => {
    if (!r.ok) throw new Error('Official coverage guide unavailable.');
    return r.json();
}).then(rules => { coverageRules = rules; render(); })
    .catch(err => { $('notice').textContent = err.message; });
async function loadChannels() {
    const [native, web] = await Promise.allSettled(['channels.json', 'bein-web-channels.json'].map(async file => {
        const response = await fetch(file);
        if (!response.ok) throw Error('Channel catalog unavailable.');
        return response.json();
    }));
    if (native.status === 'fulfilled') bundled = native.value;
    if (web.status === 'fulfilled') {
        for (const page of web.value) {
            beinWatchPages.set(page.id, { id: page.id, name: page.label, provider: page.provider,
                sport: 'Multi-sport', catalogCategory: beinGroup });
        }
    }
    adopt(await call('load'));
    render();
}
loadChannels().catch(err => { $('notice').textContent = err.message; });
refresh();
refreshViprow();
setInterval(() => {
    if (!document.hidden && tab !== 'channels' && $('date').value === localDay(Date.now())) refresh();
}, 30_000);
setInterval(() => { if (!document.hidden && tab !== 'channels') refreshViprow(); }, 60_000);
