'use strict';

function localDay(timestamp) {
    const d = new Date(timestamp);
    if (Number.isNaN(d.getTime())) return '';
    return [d.getFullYear(), String(d.getMonth() + 1).padStart(2, '0'), String(d.getDate()).padStart(2, '0')].join('-');
}

function onGuideDay(event, day) {
    if (localDay(event.startUtc) === day) return true;
    const age = Date.now() - Date.parse(event.startUtc);
    return day === localDay(Date.now()) && event.live && age >= 0 && age <= 24 * 3600_000;
}

function normalize(data, day) {
    const out = new Map();
    for (const feed of data.feeds) {
        for (const event of feed.events) {
            const competitions = event.groupings
                ? event.groupings.flatMap(group => group.competitions || [])
                : event.competitions || [event];
            for (const game of competitions) {
                const startUtc = game.date || event.date;
                const status = (game.status || event.status)?.type;
                const stopped = /POSTPONED|CANCELLED|CANCELED|ABANDONED|SUSPENDED|DELAYED/.test(status?.name || '');
                const live = !status?.completed && !stopped && status?.state === 'in';
                if (!onGuideDay({ startUtc, live }, day)) continue;
                const sides = game.competitors || [];
                const teams = sides.map(side => {
                    const team = side.team || side.athlete || side.roster || side;
                    const sets = side.linescores?.map(set => set.value).filter(score => score != null);
                    const score = typeof side.score === 'object' ? side.score?.displayValue : side.score;
                    return {
                        name: team.displayName,
                        logo: team.logo || team.headshot?.href,
                        score: status?.state === 'pre' ? undefined : score ?? sets?.join(' · ')
                    };
                });
                const isRace = feed.sport === 'Motorsport';
                const home = isRace ? event.name : teams[0]?.name || event.name;
                const away = isRace ? '' : teams[1]?.name || '';
                const id = `espn:${feed.sport}:${event.id}:${game.id || event.id}`;
                out.set(id, {
                    id, route: feed.route, updatedAt: data.fetchedAt, sport: feed.sport, startUtc, home, away, teams: isRace ? [] : teams,
                    competition: isRace ? game.type?.text || game.type?.name || game.type?.abbreviation || event.shortName
                        : event.groupings ? event.name : event.league?.name || feed.route?.split('/')[1]?.toUpperCase() || feed.sport,
                    status: status?.shortDetail || status?.description || '',
                    live, scoreState: status?.state || status?.name
                });
            }
        }
    }
    return [...out.values()];
}

const sectionSports = {
    football: 'Football', basketball: 'Basketball', tennis: 'Tennis', 'american-football': 'American football',
    'ice-hockey': 'Ice hockey', motorsports: 'Motorsport', 'formula-1': 'Motorsport', 'moto-gp': 'Motorsport',
    nascar: 'Motorsport', boxing: 'Combat', mma: 'Combat', fighting: 'Combat', wwe: 'Wrestling',
    'aussie-rules': 'Aussie rules', others: 'Other'
};

function viprowListings(html, section) {
    // A template keeps provider HTML inert. Only text and validated event paths leave it.
    const template = document.createElement('template');
    template.innerHTML = html;
    const page = template.content;
    const sections = [...new Set([...page.querySelectorAll('a[href]')].map(a => a.getAttribute('href'))
        .filter(path => /^\/sports-[a-z-]{1,50}-online$/.test(path)))];
    if (!sections.length && !page.querySelector('summary.event-summary')) {
        throw new Error('VIPRow listing format unavailable');
    }
    const events = [];
    for (const anchor of page.querySelectorAll('summary.event-summary a[href][title]')) {
        const path = anchor.getAttribute('href');
        const title = anchor.getAttribute('title').trim();
        const start = anchor.querySelector('time[content]')?.getAttribute('content');
        if (!/^\/[a-z0-9-]{1,100}\/[a-z0-9-]{1,300}-online-stream$/.test(path) || !title || !start || !localDay(start)) continue;
        const startUtc = new Date(start).toISOString();
        const [home, away = ''] = title.split(/\s+(?:v(?:s)?\.?|[–-])\s+/i, 2);
        const category = section.match(/^\/sports-([a-z-]+)-online$/)?.[1];
        const league = path.split('/')[1];
        // The live index can include sports whose category link points off site.
        const sport = category ? sectionSports[category] || category[0].toUpperCase() + category.slice(1)
            : /baseball|mlb/.test(league) ? 'Baseball' : /cricket/.test(league) ? 'Cricket' : 'Other';
        events.push({
            id: `viprow:${path}:${startUtc}`, sport, competition: league.replaceAll('-', ' '), home, away, startUtc,
            page: path, live: !category, status: category ? 'VIPRow schedule' : 'Listed live by VIPRow'
        });
    }
    return { events, sections };
}

function fixtureKey(event) {
    if (!event.home || !event.away) return '';
    const clean = name => {
        if (event.sport === 'Basketball' && /^nba$/i.test(event.competition || '') && /^LA Clippers$/i.test(name)) {
            return 'losangelesclippers';
        }
        return name.normalize('NFKD').toLowerCase().replace(/[^\p{L}\p{N}]/gu, '');
    };
    const context = [event.home, event.away, event.competition].join(' ').toLowerCase();
    const women = /women|ladies|female|féminin|\b(wnba|wta|ncaaw)\b|سيدات|نساء/.test(context);
    const ages = [...context.matchAll(/\b(?:under|u)[ -]?(\d{2})\b/g)].map(match => match[1]);
    const reserve = /\b(reserves?|youth|academy)\b/.test(context);
    return [event.sport, women, [...new Set(ages)].sort().join(','), reserve,
        ...[clean(event.home), clean(event.away)].sort()].join('|');
}

function unifiedGuide(scores, listings, catalog, day) {
    const rows = [];
    const byId = new Map();
    const byFixture = new Map();
    function merge(row, event) {
        row.relatedIds = [...new Set([...row.relatedIds, event.id])];
        row.sourceIds = [...new Set([...row.sourceIds, event.sourceId].filter(Boolean))];
        if (event.broadcasts) row.broadcasts.push(...event.broadcasts);
        if (event.page) row.page = event.page;
        if (!row.scoreState && event.live) { row.live = true; row.status = event.status; }
    }
    function add(event, allowMatch) {
        if (!onGuideDay(event, day)) return;
        const key = fixtureKey(event);
        const candidates = allowMatch && key ? (byFixture.get(key) || []).filter(row =>
            Math.abs(Date.parse(event.startUtc) - Date.parse(row.startUtc)) <= 5 * 60_000) : [];
        let row = byId.get(event.id) || (candidates.length === 1 ? candidates[0] : null);
        if (!row) {
            row = { ...event, relatedIds: [], sourceIds: [], broadcasts: [] };
            rows.push(row);
            if (key) {
                if (!byFixture.has(key)) byFixture.set(key, []);
                byFixture.get(key).push(row);
            }
        }
        merge(row, event);
        byId.set(event.id, row);
    }
    scores.forEach(event => add(event, false));
    listings.forEach(event => add(event, true));
    catalog.forEach(event => add(event, true));
    return rows.sort((a, b) => Date.parse(a.startUtc) - Date.parse(b.startUtc));
}

function linkedChannels(event, channels) {
    const matches = channels.filter(c => event.sourceIds.includes(c.id));
    for (const b of event.broadcasts) {
        const found = channels.filter(c => b.sourceId ? c.id === b.sourceId : b.provider && c.provider === b.provider &&
            (b.channelId ? c.channelId === b.channelId : b.channelName && [c.name, ...(c.aliases || [])].includes(b.channelName)));
        if (found.length === 1 && !matches.includes(found[0])) matches.push(found[0]);
    }
    return matches;
}
