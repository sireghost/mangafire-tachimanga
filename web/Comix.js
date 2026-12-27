// Read the public Comix catalog, chapter navigator and image elements.
function makeSiteReader(options, dom) {
    'use strict';
    const {one, all, text, txt, attr, unique, wait, done, error, path, image} = dom;
    const seriesPath = value => /^\/title\/[^/?#]+\/?$/.test(value) ? value.replace(/\/$/, '') : '';
    const enabled = el => el && !el.disabled && attr(el, 'aria-disabled') !== 'true';
    const loading = (root, selector) => !root || attr(root, 'aria-busy') === 'true' ||
        !!one('[aria-busy="true"], ' + selector, root);
    const currentPath = seriesPath(location.pathname);
    const cover = el => {
        const original = options.fullCovers !== false;
        const src = image(el, original);
        // The small catalog cover and the 600w title cover share the same stem.
        return original && src.includes('/images/covers/')
            ? src.replace(/@280(?=\.(?:jpe?g|png|webp)(?:[?#]|$))/i, '') : src;
    };
    // A title can appear in more than one card layout. Prefer a later
    // full-size image if the first duplicate only exposed the @280 poster.
    const betterCover = (current, candidate) => {
        if (!candidate) return current || '';
        if (!current) return candidate;
        const small = /@280(?=\.(?:jpe?g|png|webp)(?:[?#]|$))/i;
        return small.test(current) && !small.test(candidate) ? candidate : current;
    };
    function pager(root) {
        const nav = one('.npager', root);
        if (!nav) return {current: 1, next: null};
        const current = Number(txt('[aria-current="page"], .npager__num.is-active', nav));
        const forward = one('.npager__nav[aria-label="Next page"]', nav);
        const next = enabled(forward) ? forward : all('.npager__num', nav)
            .find(b => enabled(b) && Number(text(b)) === current + 1);
        return {current, next};
    }

    function catalog() {
        const root = one('.list-wrap');
        if (loading(root, '.list-loading')) return wait('catalog');
        const status = txt('.list-empty, .list-error, [role="alert"]', root);
        if (/no comics match|no results found|no comics found/i.test(status)) return done({items: [], next: false});
        if (status) return error(status.slice(0, 170));
        const nav = pager(root);
        if (nav.current !== options.page) return wait('catalog page ' + options.page);
        const entries = new Map();
        for (const card of all('.list-grid .lrow, .list-grid a.card[href]', root)) {
            const grid = card.classList.contains('card');
            const link = grid ? card : one('a.lrow__title-link', card) || one('a.lrow__poster', card);
            const url = seriesPath(path(link));
            if (!url) continue;
            const pic = one('.lrow__poster img, .card__poster-wrap img', card);
            const title = txt('.lrow__title, .card__title', card) || attr(link, 'aria-label') || attr(pic, 'alt');
            if (title) {
                const candidate = cover(pic);
                const existing = entries.get(url);
                if (existing) existing.cover = betterCover(existing.cover, candidate);
                else entries.set(url, {url, title, cover: candidate});
            }
        }
        if (!entries.size) return wait('catalog');
        return done({items: [...entries.values()], next: !!nav.next});
    }

    function details() {
        const title = txt('h1.mpage__title');
        if (!title || !currentPath) return null;
        const authors = [], artists = [], genres = [];
        for (const row of all('.mpage__credit')) {
            const label = txt('.mpage__credit-label', row);
            const names = all('.mpage__credit-name', row).map(text);
            if (/\b(?:story|author|writer)\b/i.test(label)) authors.push(...names);
            if (/\b(?:art|artist|illustrator)\b/i.test(label)) artists.push(...names);
        }
        for (const row of all('.mpage__detail')) {
            if (/^(?:genres|formats|demographics)$/i.test(txt('.mpage__detail-label', row)))
                genres.push(...all('.mpage__detail-items .mpage__chip', row).map(text));
        }
        const description = all('.mpage__desc').map(text).filter(Boolean);
        if (options.showAliases) {
            const names = unique(txt('.mpage__alts-summary').split(/\s+\/\s+/)).filter(s => s !== title);
            if (names.length) description.push('Alternative titles\n' + names.join('\n'));
        }
        return {
            url: currentPath, title, cover: cover(one('.mpage__poster img')),
            description: description.join('\n\n'), status: txt('.mpage__badge--status'),
            author: unique(authors).join(', '), artist: unique(artists).join(', '), genres: unique(genres).join(', ')
        };
    }

    function releaseTitle(name, number, volume) {
        // Some groups repeat both labels in the optional title.
        // Compare the values before removing either label, including decimals.
        const ch = /^Ch\.?\s*(\d+(?:\.\d+)?)$/i.exec(number);
        const vol = /^Vol\.?\s*(\d+(?:\.\d+)?)$/i.exec(volume || number);
        const remove = (value, label, pattern) => {
            const match = label && pattern.exec(value);
            return match && match[1] === label[1] ? value.slice(match[0].length).trim() : value;
        };
        const rest = remove(name, ch, /^Ch(?:apter)?\.?\s*(\d+(?:\.\d+)?)(?=$|\s|[-–—:])\s*[-–—:]?\s*/i);
        return remove(rest, vol, /^Vol(?:ume)?\.?\s*(\d+(?:\.\d+)?)(?=$|\s|[-–—:])\s*[-–—:]?\s*/i);
    }

    let info, expected = 1, expectedTotal = null, lastFirst = '', stable = '', since = 0;
    const chapters = [], seen = new Set();
    function resumeAt() {
        const old = options.previous || [];
        if (old.length < 20 || chapters.length < 20 || chapters.length > 240 || !expectedTotal) return 0;
        const tail = chapters.slice(-20);
        const start = old.indexOf(tail[0].url);
        const end = start + tail.length;
        if (start < 0 || end >= options.previousCount || chapters.length + options.previousCount - end !== expectedTotal)
            return 0;
        return tail.every((row, i) => row.url === old[start + i]) ? end : 0;
    }

    function series() {
        if (!info) info = details();
        if (!info) return wait('details');
        if (!options.chapters) return done({info});
        const section = one('.mpage__chapters');
        const progress = 'chapter page ' + expected;
        if (loading(section, '.mchap-loading')) return wait(progress);
        const message = txt('.mchap-empty, .mchap-error, [role="alert"]', section);
        if (message) {
            if (!chapters.length && /no (?:chapters|releases)|nothing here/i.test(message))
                return done({info, chapters: [], total: 0});
            return error(message.slice(0, 170));
        }
        const group = txt('.mpage__group button', section);
        if (group && !/^all groups$/i.test(group))
            return error('Select All groups in the Comix chapter list and retry.');
        const nav = pager(section);
        const rows = all('.mchap-list .mchap-row', section);
        if (nav.current !== expected || !rows.length) return wait(progress, 85);
        const first = path(one('.mchap-row__primary', rows[0]));
        if (!first || first === lastFirst) return wait(progress, 85);

        // A page switch can update the buttons and the rows in separate renders.
        // Match the range and the unique links before advancing to the next page.
        const hint = txt('.mchap-foot__hint', section).replace(/,/g, '');
        const range = /(\d+)\s*(?:to|[-–])\s*(\d+)\s+of\s+(\d+)/i.exec(hint);
        if (range) {
            const [, from, to, total] = range.map(Number);
            if (from !== chapters.length + 1 || to !== chapters.length + rows.length || total < to ||
                !!nav.next !== (to < total)) return wait(progress);
            if (expectedTotal !== null && expectedTotal !== total)
                return error('The release count changed while reading chapters. Please refresh.');
            expectedTotal = total;
        } else {
            // A full first page without a footer can be a long list still
            // loading. Never overwrite saved history with this partial result.
            if (hint || expectedTotal !== null || (!nav.next &&
                (rows.length >= 20 || chapters.length + rows.length < options.savedCount))) return wait(progress);
            const signature = [expected, first, rows.length, !!nav.next].join('|');
            if (stable !== signature) {
                stable = signature;
                since = Date.now();
                return wait(progress, 100);
            }
            if (Date.now() - since < 85) return wait(progress, 100);
        }

        const batch = [];
        for (const row of rows) {
            const link = one('a.mchap-row__primary[href]', row);
            const url = path(link).replace(/\/$/, '');
            if (!url.startsWith(currentPath + '/') || !/^\d[^/]*$/.test(url.slice(currentPath.length + 1)))
                return error('Unrecognized Comix chapter link on page ' + expected + '.');
            if (seen.has(url)) return error('A release moved between pages. Refresh the chapter list.');
            // Whole volumes can share the URL suffix "chapter-0" with prologues.
            const number = txt('.mchap-row__ch', link);
            const volume = txt('.mchap-row__vol', link);
            const name = releaseTitle(txt('.mchap-row__title', link), number, volume);
            const group = one('.mchap-row__group', row);
            const scanlator = text(group);
            const time = one('.mchap-row__time', row);
            batch.push({
                url, number, name, volume,
                date: attr(time, 'datetime') || text(time),
                scanlator: /^unknown(?: group)?$/i.test(scanlator) ? '' : scanlator,
                official: !!group?.classList.contains('is-official')
            });
            seen.add(url);
        }
        chapters.push(...batch);
        const resume = nav.next ? resumeAt() : 0;
        if (!nav.next || resume) {
            if (!resume && expectedTotal !== null && expectedTotal !== chapters.length)
                return error('The chapter list is incomplete. Please refresh.');
            return done({info, chapters, resume, total: expectedTotal ?? chapters.length});
        }
        if (expected >= 500) return error('Comix returned too many chapter pages.');
        lastFirst = first;
        expected++;
        nav.next.click();
        return wait('chapter page ' + expected, 125);
    }

    // Comix keeps only a window of images mounted, especially in paged mode.
    // Accumulate numbered links, revisiting any hole instead of skipping pages.
    const images = new Map();
    let pageCount = 0, pendingCount = 0, countSince = 0;
    let original = 0, missing = 1, goal = 0, lastTarget = 0, lastJump = 0, attempts = 0, ahead = 2;
    const pageNumber = el => Number((attr(el, 'aria-label').match(/^Go to page (\d+)$/i) || [])[1]);
    function reader() {
        const root = one('.rpage');
        const main = root && one('.rpage-main', root);
        if (!main || attr(root, 'aria-busy') === 'true' || attr(main, 'aria-busy') === 'true') return wait('reader');
        const controls = all('.rpage-progress__seg[aria-label]', root);
        const holders = all('.rpage-page[data-page]', main);
        const strip = main.classList.contains('rpage-main--long-strip');
        const total = controls.length || (strip ? holders.length : 0);
        if (!total) return wait('page count');
        if (total > 5000) return error('The chapter is too long to open.');
        if (strip && holders.length !== total) return wait('complete page list');
        // The progress bar can mount after the first few preview images.
        // Only use a control-free strip once its size has settled.
        if (!controls.length) {
            if (pendingCount !== total) {
                pendingCount = total;
                countSince = Date.now();
                return wait('page count', 125);
            }
            if (Date.now() - countSince < 350) return wait('page count', 125);
        } else if (!controls.some(el => pageNumber(el) === total)) return wait('page count');
        if (pageCount && total !== pageCount)
            return error('The reader page count changed. Please reopen this chapter.');
        pageCount = total;
        if (!original) original = pageNumber(one('.rpage-progress__seg.is-active', root)) || 1;
        const button = n => pageNumber(controls[n - 1]) === n ? controls[n - 1] : controls.find(e => pageNumber(e) === n);

        for (const holder of holders) {
            const n = Number(attr(holder, 'data-page'));
            if (!Number.isInteger(n) || n < 1 || n > total || images.has(n)) continue;
            const img = one('img.rpage-page__img', holder);
            if (!img) continue;
            const label = /^Page\s+(\d+)$/i.exec(attr(img, 'alt'));
            if (label && Number(label[1]) !== n) continue;
            const url = image(img);
            if (url) images.set(n, url);
        }
        while (missing <= total && images.has(missing)) missing++;
        if (missing > total) {
            if (lastTarget) button(original)?.click();
            return done({pages: Array.from({length: total}, (_, i) => images.get(i + 1))});
        }
        if (goal !== missing) {
            goal = missing;
            attempts = 0;
        } else if (lastTarget > missing && images.has(lastTarget)) {
            ahead = 0;
            attempts = 0;
        }
        if (!attempts || Date.now() - lastJump >= 240) {
            const target = attempts++ === 0 ? Math.min(missing + ahead, total) : missing;
            const action = button(target);
            if (action) action.click();
            else holders.find(h => Number(attr(h, 'data-page')) === missing)?.scrollIntoView({block: 'center'});
            lastTarget = target;
            lastJump = Date.now();
        }
        return wait('page ' + missing + ' of ' + total, 65);
    }

    return () => {
        const failure = txt('.error-state__message, .rpage-error, .mpage-error, .app-error');
        if (failure) return error(failure.slice(0, 170));
        if (options.action === 'catalog') return catalog();
        if (options.action === 'series') return series();
        if (options.action === 'reader') return reader();
        return error('Unknown operation.');
    };
}
