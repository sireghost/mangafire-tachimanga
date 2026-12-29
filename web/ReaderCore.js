// Runs in a temporary WebView. Read only the rendered site and normal controls.
function createWebReader(options) {
    'use strict';
    const one = (selector, root = document) => root.querySelector(selector);
    const all = (selector, root = document) => Array.from(root.querySelectorAll(selector));
    const text = el => (el?.textContent || '').replace(/\s+/g, ' ').trim();
    const txt = (selector, root) => text(one(selector, root));
    const attr = (el, name) => (el?.getAttribute(name) || '').trim();
    const unique = values => Array.from(new Set(values.filter(Boolean)));
    const wait = (progress, retryMs = 110) => ({state: 'wait', progress, retryMs});
    const done = data => ({state: 'done', ...data});
    const error = message => ({state: 'error', message});
    const resolve = raw => {
        if (!raw || /^(?:data|blob|javascript):/i.test(raw)) return null;
        try {
            const url = new URL(raw, location.origin + location.pathname);
            return url.protocol === 'https:' && !url.port && !url.username && !url.password ? url : null;
        } catch (_) { return null; }
    };
    const path = link => {
        const href = attr(link, 'href');
        // URL resolves parent segments automatically. Reject ambiguous links
        // before resolution so they cannot point to a different release.
        if (/%(?:2f|5c|2e)|[\x00-\x20\\|]|(?:^|\/)\.{1,2}(?:\/|$)/i.test(href.split(/[?#]/, 1)[0])) return '';
        const url = resolve(href);
        return url && url.origin === location.origin ? url.pathname : '';
    };
    const asset = (raw, cover) => {
        const url = resolve(raw);
        if (!url || url.pathname === '/' ||
            /\/(?:blank|loading|transparent|placeholder)\.(?:png|gif|webp|svg|jpe?g|avif)$/i.test(url.pathname)) return '';
        // Skip bad candidates while a valid alternative is still available.
        // Keep these checks aligned with imageUrl in Mapping.kt, which also
        // validates the final list before the host receives any pages.
        if (options.series === 'series' && !/(^|\.)mangadistrict\.com$/.test(url.hostname)) return null;
        if (options.series === 'webtoon' && !/(^|\.)(toongod\.org|tngcdn\.com)$/.test(url.hostname)) return null;
        if (options.series === 'title') {
            const allowed = cover ? options.origins.includes(url.origin) && url.pathname.startsWith('/images/covers/')
                : /^[a-z0-9-]+\.[a-z0-9-]+\.site$/.test(url.hostname) && /^\/hi\/./.test(url.pathname);
            if (!allowed) return null;
        }
        return url.href;
    };
    const poster = raw => asset(raw, true) || '';
    const coverRank = url => {
        if (/(?:-full\.|\/full\/)/i.test(url)) return 3;
        if (/(?:@280|-\d+x\d+)(?=\.(?:jpe?g|png|webp)(?:[?#]|$))|\/thumbnail\//i.test(url)) return 1;
        return 2;
    };
    const betterCover = (current, candidate) => {
        if (!current || !candidate) return current || candidate || '';
        const diff = coverRank(candidate) - coverRank(current);
        return (options.fullCovers === false ? diff < 0 : diff > 0) ? candidate : current;
    };
    const direct = ['data-src', 'data-lazy-src', 'data-original', 'data-original-src', 'data-mature-static',
        'data-default-src'];
    const small = ['data-default-src', 'data-src', 'data-lazy-src', 'src', 'data-original',
        'data-original-src', 'data-mature-static'];
    const originals = ['data-mature-static', 'data-original', 'data-original-src'];
    // Omit fullCover for a reader page. Finish at the first valid direct
    // image instead of resolving all seven attributes on every strip.
    const image = (node, fullCover) => {
        if (!node) return '';
        const cover = fullCover !== undefined;
        // A placeholder can still load. A rejected host with no other usable
        // candidates needs a prompt error, not another navigation attempt.
        let rejected = false;
        const candidate = raw => {
            const url = asset(raw, cover);
            if (url === null) rejected = true;
            return url;
        };
        const first = names => {
            for (const name of names) {
                const url = candidate(attr(node, name));
                if (url) return url;
            }
            return '';
        };
        const sized = () => responsiveImage(node, candidate, fullCover !== false)?.url;
        if (fullCover) return first(originals) || sized() || first(direct) || poster(attr(node, 'src')) || poster(node.currentSrc);
        if (cover) return first(small) || sized() || poster(node.currentSrc);
        return first(direct) || sized() || candidate(attr(node, 'src')) || candidate(node.currentSrc) ||
            (rejected ? null : '');
    };
    const site = makeSiteReader(options, {one, all, text, txt, attr, unique, wait, done, error, path, image, poster, betterCover});
    const started = Date.now();
    const comixLink = /^\/title\/([a-z0-9]+)(?:-[^/?#]+)?(?:\/(\d+)(?:-[^/?#]+)?)?$/i;
    function renamed(current, original) {
        if (options.series !== 'title') return false;
        const from = comixLink.exec(original), to = comixLink.exec(current);
        return !!from && !!to && from[1] === to[1] && from[2] === to[2];
    }
    return function read() {
        if (!options.origins.includes(location.origin)) return error('Unexpected website redirect.');
        const title = document.title || '';
        if (/just a moment|security verification|attention required|checking your browser/i.test(title) ||
            one('#challenge-running, #challenge-stage')) {
            if (Date.now() - started < 6500) return wait('website verification', 350);
            return error('Open the source in WebView, complete site verification and retry.');
        }
        if (/^(?:403|429|5\d\d)\b|access denied|too many requests/i.test(title))
            return error('The website refused this request. Check the site in WebView or try again later.');
        if (/^(?:404\b|page not found)/i.test(title)) return error('This page is no longer available.');
        if (options.action === 'series' || options.action === 'reader') {
            const current = location.pathname.replace(/\/$/, '');
            const requested = options.path.replace(/\/$/, '');
            if (current !== requested && !renamed(current, requested))
                return error('The site redirected to another title or chapter.');
        }
        return site();
    };
}
