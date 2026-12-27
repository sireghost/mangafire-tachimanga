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
            /\/(?:blank|loading|transparent|placeholder)\.(?:png|gif|webp|svg|jpe?g)$/i.test(url.pathname)) return '';
        // Skip a bad cover candidate while a valid alternative is still available.
        // Reader addresses are checked by the source before returning any pages.
        if (cover) {
            if (options.series === 'series' && !/(^|\.)mangadistrict\.com$/.test(url.hostname)) return '';
            if (options.series === 'webtoon' && !/(^|\.)(toongod\.org|tngcdn\.com)$/.test(url.hostname)) return '';
            if (options.series === 'title' && (!options.origins.includes(url.origin) ||
                !url.pathname.startsWith('/images/covers/'))) return '';
        }
        return url.href;
    };
    const poster = raw => asset(raw, true);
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
        'data-default-src', 'src'];
    const small = ['data-default-src', 'data-src', 'data-lazy-src', 'src', 'data-original',
        'data-original-src', 'data-mature-static'];
    const originals = ['data-mature-static', 'data-original', 'data-original-src'];
    // Omit fullCover for a reader page. Finish at the first valid direct
    // image instead of resolving all seven attributes on every strip.
    const image = (node, fullCover) => {
        if (!node) return '';
        const cover = fullCover !== undefined;
        const first = names => {
            for (const name of names) {
                const url = asset(attr(node, name), cover);
                if (url) return url;
            }
            return '';
        };
        const sized = () => {
            let best = '', size = 0;
            for (const key of ['data-srcset', 'srcset']) {
                // A comma can be part of a URL, including a crop query.
                for (const match of attr(node, key).matchAll(/(?:^|,\s*)(\S+)\s+(\d+(?:\.\d+)?)[wx]\s*(?=,|$)/g)) {
                    const width = Number(match[2]);
                    if (!(width > 0) || (best && (fullCover === false ? width >= size : width <= size))) continue;
                    const url = asset(match[1], cover);
                    if (url) { best = url; size = width; }
                }
            }
            return best;
        };
        if (fullCover) return first(originals) || sized() || first(direct) || poster(node.currentSrc);
        return first(cover ? small : direct) || sized() || asset(node.currentSrc, cover);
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
