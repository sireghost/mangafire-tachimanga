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
    const cdn = /^(?:[a-z0-9-]+\.)*mfcdn\d*\.(?:nl|xyz)$/i;
    const asset = raw => {
        if (!raw || !raw.trim() || /^(?:data|blob|javascript):/i.test(raw)) return null;
        try {
            const url = new URL(raw, location.origin);
            if (url.protocol !== 'https:' || url.port || url.username || url.password ||
                (url.hostname !== 'mangafire.to' && !cdn.test(url.hostname)) || url.pathname === '/' ||
                /\/(?:blank|placeholder|loading|transparent)\.(?:png|gif|webp|svg|jpe?g|avif)$/i.test(url.pathname)) return null;
            return url;
        } catch (_) { return null; }
    };
    // Compare the site's original candidates, including duplicate cards.
    // Once an @100 thumbnail is expanded its original size is no longer visible.
    const thumbnail = /@(\d+)(?=\.[a-z0-9]+$)/i;
    function cover(el, best = null) {
        const img = one('img:not(.flag)', el);
        if (!img) return best;
        const consider = (url, width) => {
            if (!url) return;
            const poster = /\/images\/poster\//i.test(url.pathname);
            const size = width ?? (Number(thumbnail.exec(url.pathname)?.[1]) || Infinity);
            if (!best || (poster && !best.poster) || (poster === best.poster && size > best.size))
                best = {url, poster, size};
        };
        for (const key of ['data-original', 'data-original-src']) consider(asset(attr(img, key)));
        const sized = responsiveImage(img, asset);
        if (sized) consider(sized.url, sized.size);
        // A fallback without an @ suffix is not necessarily a full poster.
        // The currentSrc property can point to the smallest srcset entry.
        const fallback = sized ? 0 : undefined;
        for (const key of ['data-src', 'data-lazy-src', 'src']) consider(asset(attr(img, key)), fallback);
        consider(asset(img.currentSrc), fallback);
        return best;
    }
    const highResolutionCover = best => {
        if (!best) return '';
        const url = best.url;
        if (best.poster) url.pathname = url.pathname.replace(thumbnail, '');
        if (url.hostname === 's.mfcdn.nl') url.hostname = 'mfcdn.nl';
        // Retain the existing cache key and all unrelated query parameters.
        url.searchParams.set('mf_cover', '1.6.13');
        return url.href;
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
        // A fresh WebView can display the first page before it reads the
        // requested page number. Only consume cards from the requested page.
        const nav = pages(root);
        if (nav.current !== (options.page || 1) && !/^0\b/.test(summary))
            return wait('catalog page ' + (options.page || 1));
        const results = new Map();
        for (const card of all('a[href^="/title/"], a[href^="https://mangafire.to/title/"]', root)) {
            if (card.origin && card.origin !== location.origin) continue;
            const url = card.pathname.replace(/\/$/, '');
            if (!/^\/title\/[^/]+\/?$/.test(url)) continue;
            const title = txt('.manga-row__title, .manga-card__title, .card__title, [class$="__title"]', card)
                || attr(one('img', card), 'alt') || attr(card, 'title');
            if (title) {
                const existing = results.get(url);
                if (existing) existing.cover = cover(card, existing.cover);
                else results.set(url, { url, title, cover: cover(card) });
            }
        }
        if (!results.size && !/^0\b/.test(summary) &&
            !/no (matching )?(titles|results|manga)( found)?|nothing found/i.test(visibleText(root))) {
            return wait('catalog');
        }
        for (const item of results.values()) item.cover = highResolutionCover(item.cover);
        return done({ items: Array.from(results.values()), next: !!nav.next });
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
        const description = [visibleText(one('.synopsis__text'))];
        if (options.showAliases) {
            const aliases = unique(txt('.hero__alt-text', hero).split(/\s+\/\s+/))
                .filter(name => name !== title);
            if (aliases.length) description.push('Alternative titles\n' + aliases.join('\n'));
        }
        let art = cover(hero);
        if (!art) {
            const meta = asset(attr(one('meta[property="og:image"]'), 'content'));
            if (meta && /^\/images\/poster\//i.test(meta.pathname)) art = {url: meta, poster: true};
        }
        return {
            url: location.pathname, title,
            cover: highResolutionCover(art),
            author: credits('authors'), artist: credits('artists'),
            status: label(one('.badge__dot', hero)?.parentElement),
            badges: all('.hero__badges .badge', hero).map(label),
            description: description.filter(Boolean).join('\n\n'),
            genres: unique(genres).join(', ')
        };
    }

    // Keep distinct releases of the same chapter, keyed by their actual links.
    const chapters = new Map();
    let info = null, expected = 1, previousFirst = '', stableSignature = '', stableSince = 0;
    let changedAt = 0, pending = null, oldestFirst = null;
    let menu = '', menuSince = 0, submitted = '', previousRows = null, restoreUntil = 0;
    const original = {};
    let requestedAt = 0, sawBusy = false;
    const old = options.previous || [];
    // Apply display preferences across page boundaries. Keep unnumbered
    // specials, decimal chapters and chapter numbers reused in other volumes.
    function selectedReleases() {
        let releases = Array.from(chapters.values());
        if (oldestFirst) releases.reverse();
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

    // Keep the chapter label as a second way to identify a renamed link.
    // A row can also contain discussion and other navigation links.
    const releaseLinks = section => all('.chapter a[href*="/chapter/"]', section)
        .filter(link => link.classList.contains('chapter__num') || one('.chapter__label', link));
    const rowLinks = () => releaseLinks(one('.chapters')).map(a => attr(a, 'href')).join('|');
    function chooseFilter(button, key, target, restoring = false) {
        const language = key === 'language';
        const current = txt('.dropdown__value', button) || attr(button, 'aria-label').split(':').pop().trim();
        if (current === target || (!restoring && language && flag(button) === options.flag)) return true;
        if (button.disabled || attr(button, 'aria-disabled') === 'true' || !current) return false;
        const now = Date.now(), id = key + '/' + target;
        if (submitted === id && now - changedAt < 500) return false;
        if (menu !== id) {
            menu = id;
            menuSince = now;
        }
        if (attr(button, 'aria-expanded') !== 'true') {
            if (now - changedAt < 100) return false;
            button.click();
            changedAt = now;
        }
        const choices = all('[role="option"]', button.parentElement);
        if (!choices.length) return false;
        const choice = choices.find(opt => label(opt) === target || (!restoring && language && flag(opt) === options.flag));
        if (choice) {
            if (!restoring && !original[key]) original[key] = current;
            if (!restoring) previousRows = rowLinks();
            submitted = id;
            // These listbox options commit on mouse down, before focus is lost.
            choice.dispatchEvent(new MouseEvent('mousedown', { bubbles: true, cancelable: true, button: 0, view: window }));
            if (choice.isConnected) choice.click();
            changedAt = Date.now();
            stableSignature = '';
            sawBusy = false;
        } else if (now - menuSince >= 750) {
            // A dropdown may render its selected item before its other choices.
            button.click();
            if (restoring) return true;
            pending = language ? done({ info, chapters: [] }) :
                error('Choose All types in MangaFire’s chapter filter and retry.');
        }
        return false;
    }

    function finish(value) {
        pending = value;
        // The toolbar can remount between two selections. Give each original
        // preference its own bounded chance to return, including after errors.
        for (const key of ['type', 'language']) {
            if (!original[key]) continue;
            if (!restoreUntil) restoreUntil = Date.now() + 1800;
            const field = key === 'type' ? 'Chapter type' : 'Language';
            const trigger = one('.chapters__toolbar button[aria-label^="' + field + ':"]');
            if (Date.now() < restoreUntil && (!trigger || !chooseFilter(trigger, key, original[key], true)))
                return wait('restoring ' + field.toLowerCase(), 65);
            delete original[key];
            restoreUntil = 0;
        }
        return pending;
    }

    function series() {
        if (pending) return finish(pending);
        if (!info) info = details();
        if (!info) return wait('details');
        if (!options.chapters) return done({ info });
        const section = one('.chapters');
        if (!section) return wait('chapters');
        const button = one('.chapters__toolbar button[aria-label^="Language:"]', section);
        const type = one('.chapters__toolbar button[aria-label^="Chapter type:"]', section);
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
        if (empty && !chapters.size && !button &&
            (previousRows === null || sawBusy || Date.now() - changedAt >= 900)) {
            return finish(done({ info, chapters: [] }));
        }
        if (!button || !chooseFilter(button, 'language', options.language)) return wait('language', 55);
        // Give each change time to start even if WebKit missed its busy state.
        if (!sawBusy && Date.now() - changedAt < 120) return wait('chapter filters', 60);
        if (type && !chooseFilter(type, 'type', 'All types')) return wait('chapter type', 55);
        if (previousRows !== null) {
            // A new button value can appear while the previous list remains.
            if (!sawBusy && Date.now() - changedAt < 900 && previousRows === rowLinks())
                return wait('chapter filters', 80);
            previousRows = null;
        }
        if (one('.chapters__toolbar input[aria-label="Find chapter by number"]', section)?.value?.trim())
            return finish(error('Clear the chapter number search in MangaFire’s WebView and try again.'));
        const ascending = attr(one('.chapters__sort', section), 'aria-label') === 'Oldest first';
        if (oldestFirst !== null && oldestFirst !== ascending)
            return finish(error('The chapter sort order changed. Refresh the list and try again.'));
        oldestFirst = ascending;
        const rows = releaseLinks(section);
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
        const shortHistory = !nav.next && chapters.size + rows.length < options.savedCount &&
            (rows.length === 20 || options.savedCount > expected * 20);
        const pendingPager = !nav.next && rows.length === 20;
        if (busy !== 'false' || (nav.next && rows.length !== 20) || pendingPager || shortHistory) {
            const signature = [expected, !!nav.next, ...rows.map(row => row.pathname)].join('|');
            if (stableSignature !== signature) {
                stableSignature = signature;
                stableSince = Date.now();
                return wait(progress, 85);
            }
            if (Date.now() - stableSince < (pendingPager ? 350 : 80)) return wait(progress, 85);
            if (shortHistory) {
                if (Date.now() - stableSince < 2500) return wait(progress, 200);
                return finish(error('MangaFire did not return the full saved chapter list. Please retry.'));
            }
        }
        // One in-flight page at a time, including on very fast cached responses.
        if (nav.next && Date.now() - requestedAt < 110) return wait(progress, 55);
        const before = chapters.size;
        const thisPage = new Set();
        for (const link of rows) {
            const url = link.pathname;
            if ((link.origin && link.origin !== location.origin) ||
                !/^\/title\/[^/]+\/chapter\/[^/]+\/?$/.test(url)) {
                return finish(error('Invalid chapter link on page ' + expected + '.'));
            }
            if (thisPage.has(url)) continue;
            if (chapters.has(url)) return finish(error('A release moved between pages. Refresh the chapter list.'));
            thisPage.add(url);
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
        if (!oldestFirst && nav.next && old.length >= 20 && chapters.size <= 240) {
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

    const readerPages = makePageWindow(wait, done);
    let pageCount = 0, pendingCount = 0, countSince = 0;
    const chapterId = path => {
        const match = /^\/title\/([a-z0-9]+)(?:-[^/]+)?\/chapter\/([a-z0-9_-]+)\/?$/i.exec(path);
        return match && match[1] + '/' + match[2];
    };
    function reader() {
        if (options.path && (!chapterId(options.path) || chapterId(location.pathname) !== chapterId(options.path)))
            return error('MangaFire opened a different chapter. Please check the link in WebView.');
        const root = readerNode('.reader');
        if (!root || attr(root, 'aria-busy') === 'true') return wait('reader');
        const firstControl = readerNode('.reader-progress__segment', root);
        const countMatch = attr(firstControl, 'aria-label').match(/of\s+([\d,]+)/i);
        // Most readers advertise the total on each button. Avoid collecting
        // thousands of controls and strip holders on every progress tick.
        const controls = () => Array.from(readerNodes('.reader-progress__segment', root));
        const holders = () => readerNodes('.reader-page', root);
        const total = Number(countMatch?.[1].replace(/,/g, '')) || (firstControl && controls().length) ||
            readerNodes('.swiper-slide:not(.reader-swiper__end)', root).length ||
            (readerNode('.reader-ending', root) && holders().length);
        if (!total) return wait('reader');
        if (total > 5000) return error('MangaFire returned an invalid page count.');
        if (pageCount && total !== pageCount) return error('The page count changed. Please reopen this chapter.');
        // A strip can exist before its progress controls or remaining images.
        if (!countMatch) {
            if (pendingCount !== total) {
                pendingCount = total;
                countSince = Date.now();
            }
            if (Date.now() - countSince < 350) return wait('page count', 125);
        }
        const candidates = root.querySelectorAll('img.reader-page__image, .reader-page img[alt^="Page "]');
        const pageNumber = image => {
            if (image.closest(ignoredReader)) return 0;
            const alt = attr(image, 'alt');
            if (!image.classList.contains('reader-page__image') && !/^Page \d+$/.test(alt)) return 0;
            return Number(alt.match(/Page\s+(\d+)/i)?.[1]);
        };
        // The first button can still show the preview count. Don't commit
        // to it while other controls or mounted images show a longer list.
        if (!pageCount) {
            if (countMatch && controls().some(button => {
                const label = attr(button, 'aria-label');
                const count = label.match(/of\s+([\d,]+)/i);
                return (count && Number(count[1].replace(/,/g, '')) !== total) ||
                    Number(attr(button, 'data-label') || label.match(/^Page\s+(\d+)/i)?.[1]) > total;
            })) return wait('page count');
            for (const image of candidates) if (pageNumber(image) > total) return wait('page count');
        }
        pageCount = total;
        const control = n => {
            if (!firstControl) return null;
            const labeled = readerNode('.reader-progress__segment[data-label="' + n + '"]', root);
            if (labeled) return labeled;
            // Some readers expose only aria-label, including reversed controls.
            const buttons = controls();
            const match = buttons.find(el => Number(attr(el, 'aria-label').match(/^Page\s+(\d+)/i)?.[1]) === n);
            if (match || buttons.length !== total || attr(firstControl, 'data-label') || countMatch) return match;
            return buttons[n - 1];
        };
        for (const image of candidates) {
            const index = pageNumber(image);
            if (!(index >= 1 && index <= total) || !readerPages.needsImage(index, image)) continue;
            const url = asset(attr(image, 'data-original')) || asset(attr(image, 'data-original-src')) ||
                asset(attr(image, 'data-src')) ||
                asset(attr(image, 'data-lazy-src')) || responsiveImage(image, asset)?.url ||
                asset(attr(image, 'src')) || asset(image.currentSrc);
            if (url) readerPages.record(index, url.href);
        }
        return readerPages.advance(total, () => {
            const active = readerNode('.reader-progress__segment--active', root);
            return Number(attr(active, 'data-label') || attr(active, 'aria-label').match(/^Page\s+(\d+)/i)?.[1]);
        }, n => {
            const button = control(n);
            if (button) {
                if (button.disabled || attr(button, 'aria-disabled') === 'true') return false;
                button.click();
            } else {
                const slots = holders();
                if (slots.length !== total || !slots[n - 1]?.scrollIntoView) return false;
                slots[n - 1].scrollIntoView({block: 'center'});
            }
        });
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
