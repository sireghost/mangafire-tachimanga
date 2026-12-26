// Installed once in a temporary WebView. Kotlin polls the returned function.
// Only visible catalog, series and reader elements are used. No network hooks.
function makeMangaFireReader(options) {
    'use strict';
    const one = (selector, root = document) => root.querySelector(selector);
    const all = (selector, root = document) => Array.from(root.querySelectorAll(selector));
    const label = el => (el && el.textContent || '').replace(/\s+/g, ' ').trim();
    const txt = (selector, root) => label(one(selector, root));
    const attr = (el, name) => el && el.getAttribute(name) || '';
    const visibleText = el => (el && (el.innerText || el.textContent) || '').trim();
    const unique = list => Array.from(new Set(list.filter(Boolean)));
    const wait = progress => ({ state: 'wait', progress });
    const done = data => ({ state: 'done', ...data });
    const error = message => ({ state: 'error', message });
    const flag = el => (attr(one('img.flag', el), 'src').split('/').pop() || '').split('.')[0];
    // MangaFire's catalog deliberately sends a 100x150 poster. Prefer the
    // full poster URL, switch to the canonical CDN host, and add a versioned
    // query so Tachimanga does not keep a previously cached thumbnail after an
    // extension upgrade.
    const highResolutionCover = url => {
        const full = String(url || '')
            .replace(/@\d+(?=\.[a-z0-9]+(?:[?#]|$))/i, '')
            .replace(/^https:\/\/s\.mfcdn\.nl\b/i, 'https://mfcdn.nl');
        if (!full) return '';
        return full + (full.includes('?') ? '&' : '?') + 'mf_cover=1.6.5';
    };
    const cover = el => {
        const img = one('img:not(.flag)', el);
        const candidates = img ? [
            img.currentSrc,
            img.getAttribute('src'),
            attr(img, 'data-src'),
            attr(img, 'data-original'),
            attr(img, 'data-lazy-src'),
            attr(img, 'data-original-src'),
        ] : [];
        // Ignore placeholders when a lazy-loaded poster URL is available.
        const url = candidates.find(value => /\/images\/poster\//i.test(value || '') &&
            !/placeholder|blank|transparent/i.test(value)) || candidates.find(Boolean) || '';
        return highResolutionCover(url);
    };
    const pages = root => {
        const current = Number(txt('.pagination [aria-current="page"]', root)) || 1;
        const next = all('.pagination button', root).find(el => Number(label(el)) === current + 1)
            || one('.pagination button[aria-label="Next page"]', root);
        return { current, next: next && !next.disabled && attr(next, 'aria-disabled') !== 'true' ? next : null };
    };

    function catalog() {
        const root = one('.results, [aria-label="Results"]');
        if (!root) return wait('catalog');
        const summary = txt('.results__count', root);
        if (/loading/i.test(summary)) return wait('catalog');
        const results = new Map();
        for (const card of all('a[href^="/title/"]', root)) {
            const url = card.pathname;
            if (!/^\/title\/[^/]+\/?$/.test(url)) continue;
            const title = txt('.manga-row__title, .manga-card__title, .card__title, [class$="__title"]', card)
                || attr(one('img', card), 'alt') || attr(card, 'title');
            if (title) results.set(url, { url, title, cover: cover(card) });
        }
        if (!results.size && !/^0\b/.test(summary) &&
            !/no (matching )?(titles|results|manga)( found)?|nothing found/i.test(visibleText(root))) {
            return wait('catalog');
        }
        return done({ items: Array.from(results.values()), next: !!pages(root).next });
    }

    function details() {
        const hero = one('.hero');
        if (!hero) return null;
        const title = txt('.hero__title, h1', hero);
        if (!title) return null;
        const credits = field => unique(all('.hero__credits a[href*="' + field + '="]', hero).map(label)).join(', ');
        const genres = [];
        for (const group of all('.chip-group')) {
            if (/^(genres|themes)$/i.test(txt('.chip-group__label', group))) {
                genres.push(...all('a.chip', group).map(label));
            }
        }
        return {
            url: location.pathname, title,
            cover: cover(hero),
            author: credits('authors'), artist: credits('artists'),
            status: label(one('.badge__dot', hero)?.parentElement),
            badges: all('.hero__badges .badge', hero).map(label),
            description: visibleText(one('.synopsis__text')),
            genres: unique(genres).join(', ')
        };
    }

    // Keep distinct releases of the same chapter, keyed by their actual links.
    const chapters = new Map();
    let expected = 1, previousFirst = '', stableSignature = '', stableSince = 0;
    let changedAt = 0, originalLanguage = null, restoreStage = 0, pending = null;
    const old = options.previous || [];

    function chooseLanguage(button, target, restoring) {
        if (button.disabled) return false;
        const current = txt('.dropdown__value', button);
        if (current === target || (!restoring && flag(button) === options.flag)) return true;
        if (Date.now() - changedAt < 400) return false;
        if (attr(button, 'aria-expanded') !== 'true') {
            button.click();
            changedAt = Date.now();
            return false;
        }
        const choices = all('[role="option"]', button.parentElement);
        if (!choices.length) return false;
        const choice = choices.find(opt => label(opt) === target || (!restoring && flag(opt) === options.flag));
        if (choice) {
            if (!restoring && originalLanguage === null) originalLanguage = current;
            // These listbox options commit on mouse down, before focus is lost.
            choice.dispatchEvent(new MouseEvent('mousedown', { bubbles: true, cancelable: true, button: 0, view: window }));
            if (choice.isConnected) choice.click();
            changedAt = Date.now();
            stableSignature = '';
        } else {
            button.click();
            if (!restoring) pending = done({ info: details(), chapters: [] });
            else originalLanguage = null;
        }
        return false;
    }

    function series() {
        const info = details();
        if (!info) return wait('details');
        if (!options.chapters) return done({ info });
        const section = one('.chapters');
        if (!section) return wait('chapters');
        const button = one('.chapters__toolbar button[aria-label^="Language:"]', section);
        if (pending) {
            // Language is a site preference. Put it back when this list is complete.
            if (originalLanguage && button && restoreStage++ < 10 &&
                !chooseLanguage(button, originalLanguage, true)) return wait('restoring language');
            return pending;
        }
        const status = txt('.section__status, .chapters__empty', section);
        if (/could not be loaded|failed to load|too many requests|try again|unavailable/i.test(status)) {
            pending = error(status.slice(0, 170));
            return wait('finishing chapters');
        }
        if (/no chapters|no releases|nothing here|no results/i.test(status) && !chapters.size && !button) {
            return done({ info, chapters: [] });
        }
        if (!button || !chooseLanguage(button, options.language, false)) return wait('language');
        if (Date.now() - changedAt < 300) return wait('language');
        const rows = all('.chapter a.chapter__num[href*="/chapter/"]', section);
        if (!rows.length) {
            if (!chapters.size && /no chapters|no releases|nothing here|no results/i.test(status)) {
                pending = done({ info, chapters: [] });
            }
            return wait('chapters ' + expected);
        }
        const nav = pages(section);
        if (nav.current !== expected || rows[0].pathname === previousFirst ||
            rows.some(row => flag(row) && flag(row) !== options.flag)) return wait('chapters ' + expected);
        // The site updates the page button before replacing the old chapter rows.
        const signature = [expected, rows[0].pathname, rows[rows.length - 1].pathname, !!nav.next].join('|');
        if (stableSignature !== signature) {
            stableSignature = signature;
            stableSince = Date.now();
            return wait('chapters ' + expected);
        }
        if (Date.now() - stableSince < 80) return wait('chapters ' + expected);
        for (const link of rows) {
            const url = link.pathname;
            if (!/^\/title\/[^/]+\/chapter\/[^/]+\/?$/.test(url)) continue;
            const row = link.closest('.chapter');
            const number = txt('.chapter__label', link);
            chapters.set(url, {
                url, number, name: txt('.chapter__name', link), volume: txt('.chapter__vol', link),
                official: !!one('.chapter__official, [aria-label="Official"]', link),
                date: txt('.chapter__time', row)
            });
        }
        if (!chapters.size) return error('No valid chapter links were found.');
        // For library updates reuse a previously fetched tail only after 20 exact URL matches.
        const seen = Array.from(chapters.keys());
        let resume = 0;
        if (seen.length >= 20 && old.length >= 20) {
            // A few new releases can appear above the old list. Find the first
            // contiguous 20-link match instead of waiting for every page.
            for (let offset = 0; offset <= seen.length - 20 && !resume; offset++) {
                const start = old.indexOf(seen[offset]);
                if (start >= 0 && seen.slice(offset, offset + 20)
                    .every((url, i) => old[start + i] === url)) resume = start + 20;
            }
        }
        if (!nav.next || resume) {
            pending = done({ info, chapters: Array.from(chapters.values()), resume: nav.next ? resume : 0 });
            if (!originalLanguage) return pending;
            return wait('finishing chapters');
        }
        if (expected >= 500) return error('MangaFire returned too many chapter pages.');
        previousFirst = rows[0].pathname;
        expected++;
        nav.next.click();
        return wait('chapters ' + expected);
    }

    const images = new Map();
    let firstPage = 0, attempts = 0, lastCount = 0;
    function reader() {
        const root = one('.reader');
        if (!root) return wait('reader');
        const controls = all('.reader-progress__segment', root);
        const countMatch = attr(controls[0], 'aria-label').match(/of\s+(\d+)/i);
        const holders = all('.reader-page', root);
        const total = Number(countMatch && countMatch[1]) || controls.length ||
            all('.swiper-slide:not(.reader-swiper__end)', root).length ||
            (one('.reader-ending', root) && holders.length);
        if (!total || total > 5000) return wait('reader');
        if (!firstPage) firstPage = Number(attr(one('.reader-progress__segment--active', root), 'data-label')) || 1;
        for (const image of all('img.reader-page__image', root)) {
            const index = Number((attr(image, 'alt').match(/Page\s+(\d+)/i) || [])[1]);
            const url = image.currentSrc || image.src;
            if (index >= 1 && index <= total && /^https:\/\//.test(url)) images.set(index, url);
        }
        const ordered = [];
        for (let i = 1; i <= total; i++) {
            if (!images.has(i)) break;
            ordered.push(images.get(i));
        }
        if (ordered.length === total) {
            if (attempts && controls[firstPage - 1]) controls[firstPage - 1].click();
            return done({ pages: ordered });
        }
        if (lastCount !== images.size) attempts = 0;
        lastCount = images.size;
        const missing = ordered.length + 1;
        // A paged reader keeps a small window of neighboring images mounted.
        // A long-strip reader can lazy-load them as they enter the viewport.
        if (attempts++ % 3 === 0) {
            const target = attempts === 1 ? Math.min(missing + 3, total) : missing;
            const button = controls.find(el => Number(attr(el, 'data-label')) === target) || controls[target - 1];
            if (button) button.click();
            else if (holders[missing - 1]) holders[missing - 1].scrollIntoView({ block: 'center' });
        }
        return wait('page ' + missing + ' of ' + total);
    }

    return function read() {
        if (location.origin !== 'https://mangafire.to') return error('Unexpected website redirect.');
        if (/just a moment|attention required|security verification/i.test(document.title) ||
            one('#challenge-running, #challenge-stage')) {
            return error('Open MangaFire in the app’s WebView, complete verification, then retry.');
        }
        const code = txt('.error-state__code');
        if (code === '403' || code === '429') {
            return error('MangaFire refused this request (' + code + '). Check the page in WebView or try again later.');
        }
        const status = txt('.error-state__text, .results .section__status, .reader-error, .results__error, .error-page');
        if (/could not be loaded|failed to load|too many requests|try again|not found|unavailable/i.test(status) &&
            !/no (matching )?(titles|results|manga)/i.test(status)) {
            return error(status.slice(0, 170));
        }
        if (options.action === 'catalog') return catalog();
        if (options.action === 'series') return series();
        if (options.action === 'reader') return reader();
        return error('Unknown MangaFire operation.');
    };
}
