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
    const absolute = raw => {
        if (!raw || /^(?:data|blob|javascript):/i.test(raw)) return '';
        try {
            const url = new URL(raw, location.origin + location.pathname);
            return url.protocol === 'https:' && !url.port && !url.username && !url.password ? url.href : '';
        } catch (_) { return ''; }
    };
    const path = link => {
        const url = absolute(attr(link, 'href'));
        return url && url.startsWith(location.origin + '/') ? new URL(url).pathname : '';
    };
    const image = (node, cover = false) => {
        if (!node) return '';
        const candidates = [];
        if (cover) {
            for (const key of ['data-srcset', 'srcset']) {
                for (const entry of attr(node, key).split(',')) {
                    const [url, width] = entry.trim().split(/\s+/);
                    if (url && /^\d+w$/.test(width)) candidates.push([parseInt(width, 10), url]);
                }
            }
        }
        const list = candidates.sort((a, b) => b[0] - a[0]).map(c => c[1]);
        list.push(...['data-src', 'data-lazy-src', 'data-original', 'data-original-src', 'data-mature-static', 'data-default-src', 'src'].map(k => attr(node, k)), node.currentSrc);
        return list.map(absolute).find(url => url && !/\/(?:blank|loading|transparent|placeholder)\.(?:png|gif|webp|svg)/i.test(url)) || '';
    };
    const site = makeSiteReader(options, {one, all, text, txt, attr, unique, wait, done, error, absolute, path, image});
    const started = Date.now();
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
            if (current !== options.path.replace(/\/$/, '')) return error('The site redirected to another title or chapter.');
        }
        return site();
    };
}
