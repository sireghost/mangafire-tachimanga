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
    const wait = (progress, retryMs = 100) => ({ state: 'wait', progress, retryMs });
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
        return full + (full.includes('?') ? '&' : '?') + 'mf_cover=1.6.13';
    };
    const cover = el => {
        const img = one('img:not(.flag)', el);
        const srcset = img ? ['data-srcset', 'srcset'].flatMap(key =>
            attr(img, key).split(',').map(value => {
                const parts = value.trim().split(/\s+/);
                const width = Number((parts[1] || '').replace(/w$/, '')) || 0;
                try { return [width, new URL(parts[0], location.origin).href]; }
                catch (_) { return [width, parts[0] || '']; }
            })).sort((a, b) => b[0] - a[0]).map(value => value[1]) : [];
        const candidates = img ? [
            ...srcset,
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
        if (/loading/i.test(summary) || attr(root, 'aria-busy') === 'true') return wait('catalog');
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
    let info = null, expected = 1, previousFirst = '', stableSignature = '', stableSince = 0;
    let changedAt = 0, originalLanguage = null, restoreStage = 0, pending = null;
    let requestedAt = 0, sawBusy = false;
    const old = options.previous || [];
    // Apply display preferences across page boundaries. Keep unnumbered
    // specials, decimal chapters and chapter numbers reused in other volumes.
    function selectedReleases() {
        let releases = Array.from(chapters.values());
        if (options.preferVolumes) {
            const collected = releases.filter(row => row.volume);
            if (collected.length) releases = collected;
        }
        if (!options.mergeDuplicates) return releases;
        const groups = new Map();
        for (const row of releases) {
            const match = row.number.match(/^(?:Ch(?:apter)?\.?\s*#?\s*)?(\d+(?:\.\d+)?)$/i);
            if (!match || /\b(?:bonus|extra|special|side story|epilogue|prologue|part\s*\d+)\b/i.test(row.name)) continue;
            const number = match[1];
            if (!groups.has(number)) groups.set(number, []);
            groups.get(number).push(row);
        }
        const chosen = new Map();
        const hidden = new Set();
        for (const group of groups.values()) {
            if (group.length < 2) continue;
            const volumes = unique(group.map(row => row.volume));
            const buckets = new Map();
            for (const row of group) {
                const key = volumes.length > 1 ? row.volume : '';
                if (!buckets.has(key)) buckets.set(key, []);
                buckets.get(key).push(row);
            }
            for (const versions of buckets.values()) {
                if (!versions.some(row => row.official) || !versions.some(row => !row.official)) continue;
                const preferred = versions.find(row => row.official === !!options.preferOfficial);
                chosen.set(versions[0], preferred);
                for (const other of versions.slice(1)) hidden.add(other);
            }
        }
        return releases.filter(row => !hidden.has(row)).map(row => chosen.get(row) || row);
    }

    function chooseLanguage(button, target, restoring) {
        if (button.disabled) return false;
        const current = txt('.dropdown__value', button);
        if (current === target || (!restoring && flag(button) === options.flag)) return true;
        if (attr(button, 'aria-expanded') !== 'true') {
            if (Date.now() - changedAt < 100) return false;
            button.click();
            changedAt = Date.now();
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
            sawBusy = false;
        } else {
            button.click();
            if (!restoring) pending = done({ info, chapters: [] });
            else originalLanguage = null;
        }
        return false;
    }

    function series() {
        if (!info) info = details();
        if (!info) return wait('details');
        if (!options.chapters) return done({ info });
        const section = one('.chapters');
        if (!section) return wait('chapters');
        const button = one('.chapters__toolbar button[aria-label^="Language:"]', section);
        function finish(value) {
            pending = value;
            // Language is a site preference. Put it back when this list is complete.
            if (originalLanguage && button && restoreStage++ < 20 &&
                !chooseLanguage(button, originalLanguage, true)) return wait('restoring language', 55);
            return pending;
        }
        if (pending) return finish(pending);
        const status = txt('.section__status, .chapters__empty', section);
        if (/could not be loaded|failed to load|too many requests|try again|unavailable/i.test(status)) {
            return finish(error(status.slice(0, 170)));
        }
        const progress = 'chapters ' + expected;
        const busy = attr(one('.chapters__list', section), 'aria-busy');
        if (busy === 'true') {
            sawBusy = true;
            return wait(progress, 65);
        }
        const empty = /no chapters|no releases|nothing here|no results/i.test(status);
        if (empty && !chapters.size && !button) {
            return done({ info, chapters: [] });
        }
        if (!button || !chooseLanguage(button, options.language, false)) return wait('language', 55);
        // Give the language change time to start even if WebKit missed its busy state.
        if (!sawBusy && Date.now() - changedAt < 120) return wait('language', 60);
        const rows = all('.chapter a.chapter__num[href*="/chapter/"]', section);
        if (!rows.length) {
            if (!chapters.size && empty) return finish(done({ info, chapters: [] }));
            return wait(progress, 65);
        }
        const nav = pages(section);
        if (nav.current !== expected || rows[0].pathname === previousFirst) return wait(progress, 65);
        for (const row of rows) {
            const language = flag(row);
            if (language && language !== options.flag) return wait(progress, 65);
        }
        // MangaFire leaves the old rows in place while aria-busy is true. Once
        // false, a complete new page can be consumed on the very first poll.
        // Retain a stability check for older layouts without that signal.
        if (busy !== 'false' || (nav.next && rows.length !== 20)) {
            const signature = [expected, !!nav.next, ...rows.map(row => row.pathname)].join('|');
            if (stableSignature !== signature) {
                stableSignature = signature;
                stableSince = Date.now();
                return wait(progress, 85);
            }
            if (Date.now() - stableSince < 80) return wait(progress, 85);
        }
        // One in-flight page at a time, including on very fast cached responses.
        if (nav.next && Date.now() - requestedAt < 110) return wait(progress, 55);
        const before = chapters.size;
        for (const link of rows) {
            const url = link.pathname;
            if (!/^\/title\/[^/]+\/chapter\/[^/]+\/?$/.test(url)) {
                return finish(error('Invalid chapter link on page ' + expected + '.'));
            }
            const row = link.closest('.chapter');
            const number = txt('.chapter__label', link);
            chapters.set(url, {
                url, number, name: txt('.chapter__name', link), volume: txt('.chapter__vol', link),
                official: !!one('.chapter__official, [aria-label="Official"]', row),
                date: txt('.chapter__time', row)
            });
        }
        if (chapters.size === before) return finish(error('Chapter pagination did not advance.'));
        // Only a matching suffix can join the two lists. A match in the
        // middle could discard changes further down the freshly read page.
        let resume = 0, selected = null;
        // Compare the same filtered order that the host saved. Bound the work
        // when a changed list forces a complete scan of a long series.
        if (nav.next && old.length >= 20 && chapters.size <= 240) {
            selected = selectedReleases();
            const recent = selected.slice(-20).map(row => row.url);
            const start = old.indexOf(recent[0]);
            if (recent.length === 20 && start >= 0 && recent.every((url, i) => old[start + i] === url) &&
                start + 20 < (options.previousCount || old.length)) resume = start + 20;
        }
        if (!nav.next || resume) {
            return finish(done({ info, chapters: selected || selectedReleases(), resume }));
        }
        if (expected >= 500) return finish(error('MangaFire returned too many chapter pages.'));
        previousFirst = rows[0].pathname;
        expected++;
        requestedAt = Date.now();
        nav.next.click();
        return wait('chapters ' + expected, 110);
    }

    const images = new Map();
    let firstPage = 0, attempts = 0, nextMissing = 1, lastJump = 0;
    let lastMissing = 0, lastTarget = 0, lookAhead = 3;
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
        while (nextMissing <= total && images.has(nextMissing)) nextMissing++;
        if (nextMissing > total) {
            if (attempts && controls[firstPage - 1]) controls[firstPage - 1].click();
            return done({ pages: Array.from({ length: total }, (_, i) => images.get(i + 1)) });
        }
        const missing = nextMissing;
        if (missing !== lastMissing) {
            attempts = 0;
            lastMissing = missing;
            // Some readers mount just one page at a time. Never jump past a
            // gap unless the rendered window shows there are neighbors.
            lookAhead = Math.min(lookAhead, Math.max(0, missing - (lastTarget || firstPage) - 1));
        } else if (lastTarget > missing && images.has(lastTarget)) {
            // The window only rendered ahead of the target. Go straight back
            // to the missing image and keep smaller jumps for this chapter.
            lookAhead = 0;
            attempts = 0;
        }
        // A paged reader keeps a small window of neighboring images mounted.
        // A long-strip reader can lazy-load them as they enter the viewport.
        if (!attempts || Date.now() - lastJump >= 220) {
            const target = attempts++ === 0 ? Math.min(missing + lookAhead, total) : missing;
            lastTarget = target;
            lastJump = Date.now();
            const button = controls.find(el => Number(attr(el, 'data-label')) === target) || controls[target - 1];
            if (button) button.click();
            else if (holders[missing - 1]) holders[missing - 1].scrollIntoView({ block: 'center' });
        }
        return wait('page ' + missing + ' of ' + total, 45);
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
