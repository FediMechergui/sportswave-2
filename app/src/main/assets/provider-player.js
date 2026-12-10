(() => {
    'use strict';

    const site = 'https://freeshot.live';
    const watchPath = /^\/live-tv\/bein-sports-(?:[2-9]-|news-)?arabia\/\d+\/?$/;
    const embedPath = /^\/embed\/beINSPORTS(?:AR[2-9]?|NEWSAR)\.php$/;
    const playerPath = /^\/player\/beINAR(?:[2-9]|NEWS)?$/;
    const styleId = 'sportswave-provider-layout';

    function addStyle(doc, css) {
        const style = doc.createElement('style');
        style.id = styleId;
        style.textContent = css;
        doc.head.appendChild(style);
    }

    function apply(doc) {
        const url = new URL(doc.URL);
        if (doc.getElementById(styleId)) return;
        if (url.origin === 'https://www.beinsportsxtra.com' && /^\/beinsportsxtra\/?$/.test(url.pathname)) {
            const frame = doc.querySelector('aside iframe[src^="https://vimeo.com/event/"]');
            const section = frame && frame.closest('section');
            const heading = section && section.querySelector('h2');
            if (heading && heading.textContent.trim() === 'Watch beIN SPORTS XTRA Live' &&
                    /^https:\/\/vimeo\.com\/event\/\d+\/embed$/.test(frame.src)) {
                frame.setAttribute('data-sportswave-xtra-player', '');
                addStyle(doc, `
                    iframe[data-sportswave-xtra-player] {
                        position: fixed !important; top: 0 !important; left: 0 !important;
                        width: 100vw !important; height: 100vh !important; border: 0 !important; z-index: 1;
                    }
                    aside [id^="div-gpt-ad-"] { display: none !important; }
                `);
            }
            return;
        }
        if (url.origin === 'https://www.viprow.lc' && /^\/[a-z0-9-]+\/[a-z0-9-]+-online-stream(?:-[1-9]\d?)?$/.test(url.pathname)) {
            if (doc.querySelector('.vip-row-left .stream-links-menu') && doc.querySelector('.vip-row-left .ratio-16x9')) {
                addStyle(doc, `
                    nav.navbar, .stream-native-banner, .vip-row-right, .vip-row-right-0,
                    .vip-row-left button.btn-danger[data-openuri][data-open="_blank"] { display: none !important; }
                    .vip-row-left { flex: 0 0 100% !important; max-width: 100% !important; width: 100% !important; }
                `);
            }
            return;
        }
        if (url.origin === 'https://viprow.im' && /^\/sports\/[^/]+\/[^/]+\/\d+\/$/.test(url.pathname)) {
            if (doc.querySelector('.ft-main.js-main-content')) {
                addStyle(doc, '.ft-ad, .ft-navg, .ft-asidebar { display: none !important; }');
            }
            return;
        }
        if (url.origin === 'https://todaystreams.cc' && /^\/play\/[a-zA-Z0-9_-]+\/?$/.test(url.pathname)) {
            if (doc.querySelector('.player-col .iframe-host')) {
                addStyle(doc, '#banner-bottom.banner { display: none !important; }');
            }
            return;
        }
        if (url.origin !== site) return;
        const watch = watchPath.test(url.pathname);
        if (!watch && !embedPath.test(url.pathname)) return;

        const selector = watch ? '.videoWrapper > iframe#thatframe' : '#video_wrapper > iframe.embed-responsive-item';
        const frame = doc.querySelector(selector);
        if (!frame) return;
        const child = new URL(frame.src, url);
        const expected = watch ? child.origin === site && embedPath.test(child.pathname)
            : child.origin === 'https://wideiptv.top' && playerPath.test(child.pathname);
        if (!expected) return;
        addStyle(doc, `
            html, body { margin: 0 !important; overflow: hidden !important; background: black !important; }
            ${selector} {
                position: fixed !important; top: 0 !important; left: 0 !important; border: 0 !important;
                padding: 0 !important; width: 100% !important; height: 100% !important;
                max-width: none !important; max-height: none !important;
            }
        ` + (watch ? `
            nav.navbar, #right_sidebar_hide, #episodes_all, .single-footer, .vfx_movie_section_block,
            .add_banner_section, #aiscore-free, footer { display: none !important; }
        ` : `
            #ad_container, #fixedban { display: none !important; }
        `));

        // Older WebViews can inject only in the top document. The provider owns this nested frame too.
        if (watch) {
            const applyToEmbed = () => {
                try {
                    if (frame.contentDocument) apply(frame.contentDocument);
                } catch (error) { /* A redirected frame is subject to the browser's origin policy. */ }
            };
            frame.addEventListener('load', applyToEmbed);
            applyToEmbed();
        }
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', () => apply(document), { once: true });
    } else {
        apply(document);
    }
})();
