// Read the public Comix catalog, chapter navigator and image elements.
function makeSiteReader(options, dom) {
    'use strict';
    const {one, all, text, txt, attr, unique, wait, done, error, path, image, poster, betterCover} = dom;
    const seriesPath = value => /^\/title\/[^/?#]+\/?$/.test(value) ? value.replace(/\/$/, '') : '';
    const enabled = el => el && !el.disabled && attr(el, 'aria-disabled') !== 'true';
    const loading = (root, selector) => !root || attr(root, 'aria-busy') === 'true' ||
        !!one('[aria-busy="true"], ' + selector, root);
    const currentPath = seriesPath(location.pathname);
    const cover = el => image(el, options.fullCovers !== false);
    // Compare the site's original card URLs before expanding an @280 thumbnail.
    const fullCover = src => options.fullCovers !== false
        ? src.replace(/@280(?=\.(?:jpe?g|png|webp)(?:[?#]|$))/i, '') : src;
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
        for (const item of entries.values()) item.cover = fullCover(item.cover);
        return done({items: [...entries.values()], next: !!nav.next});
    }

    function details() {
        const title = txt('h1.mpage__title') || txt('.mpage h1');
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
        const incomplete = one('.mpage__badge--incomplete');
        const counts = /([\d,]+)\s*\/\s*([\d,]+)/.exec(text(incomplete));
        if (counts) description.push('Available on Comix: ' + counts[1] + ' of ' + counts[2] + ' chapters.');
        if (options.showAliases) {
            const names = unique(txt('.mpage__alts-summary').split(/\s+\/\s+/)).filter(s => s !== title);
            if (names.length) description.push('Alternative titles\n' + names.join('\n'));
        }
        return {
            url: currentPath, title, cover: fullCover(cover(one('.mpage__poster img')) ||
                poster(attr(one('meta[property="og:image"]'), 'content'))),
            description: description.join('\n\n'), status: txt('.mpage__badge--status'), incomplete: !!incomplete,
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
    let activeSort = null, originalGroup = '', pending = null, askedAt = null, changedAt = null;
    let beforeGroup = null;
    function primaryLink(row) {
        const link = one('a.mchap-row__primary[href]', row);
        if (link) return link;
        const choices = all('a[href]', row).filter(a => one('.mchap-row__ch, .mchap-row__vol', a));
        return choices.length === 1 ? choices[0] : null;
    }
    const releaseLinks = section => all('.mchap-list .mchap-row', section)
        .map(row => attr(primaryLink(row), 'href')).join('|');
    // A site preference may hide all other releases. Only change the real
    // group menu, then restore the original selection before returning.
    function chooseGroup(section, target, restoring) {
        const now = Date.now();
        if (askedAt === null) askedAt = now;
        if (now - askedAt > 1800) return false;
        const trigger = section && one('.mpage__group button[aria-expanded]', section);
        if (!trigger) return restoring ? null : false;
        if (text(trigger) === target) return true;
        if (!enabled(trigger)) return null;
        if (attr(trigger, 'aria-expanded') !== 'true') {
            if (changedAt !== null && now - changedAt < 350) return null;
            trigger.click();
            changedAt = now;
            return null;
        }
        const items = all('.mpage__group button[role="menuitemradio"]', section);
        if (!items.length) return null;
        const item = items.find(el => text(el) === target && enabled(el));
        if (!item) return null;
        if (!restoring) {
            if (!originalGroup) originalGroup = text(trigger);
            beforeGroup = releaseLinks(section);
        }
        item.click();
        changedAt = now;
        return null;
    }

    function finish(result) {
        if (!originalGroup || result.state === 'wait') return result;
        if (!pending) {
            pending = result;
            askedAt = changedAt = null;
        }
        const section = one('.mpage__chapters');
        if (chooseGroup(section, originalGroup, true) === null) return wait('restoring group', 90);
        originalGroup = '';
        return pending;
    }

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
        if (loading(section, '.mchap-loading')) {
            if (section) beforeGroup = null;
            return wait(progress);
        }
        const group = txt('.mpage__group button', section);
        if (group && !/^all groups$/i.test(group)) {
            if (chapters.length || chooseGroup(section, 'All groups', false) === false)
                return error('Select All groups in the Comix chapter list and retry.');
            return wait('chapter groups', 90);
        }
        if (originalGroup && !group) {
            if (Date.now() - changedAt < 1800) return wait('chapter groups', 90);
            return error('Could not confirm the Comix group selection. Refresh the list and try again.');
        }
        if (beforeGroup !== null) {
            // Some pages update the trigger first and render the releases later.
            if (Date.now() - changedAt < 900 && beforeGroup === releaseLinks(section))
                return wait('chapter groups', 90);
            beforeGroup = null;
        }
        if (one('.mchap-search input', section)?.value?.trim())
            return error('Clear the chapter search on Comix and try again.');
        const sort = attr(one('.mchap-toolbar__sort button[aria-pressed="true"]', section), 'title');
        if (activeSort !== null && activeSort !== sort)
            return error('The chapter sort order changed. Refresh the list and try again.');
        activeSort = sort;
        const ascending = /\(asc\)/i.test(sort);
        const message = txt('.mchap-empty, .mchap-error, [role="alert"]', section);
        if (message) {
            if (!chapters.length && /no (?:chapters|releases)|nothing here/i.test(message))
                return done({info, chapters: [], total: 0});
            return error(message.slice(0, 170));
        }
        const nav = pager(section);
        const rows = all('.mchap-list .mchap-row', section);
        if (nav.current !== expected || !rows.length) return wait(progress, 85);
        const first = path(primaryLink(rows[0]));
        if (!first || first === lastFirst) return wait(progress, 85);

        // A page switch can update the buttons and the rows in separate renders.
        // Match the range and the unique links before advancing to the next page.
        const hint = txt('.mchap-foot__hint', section).replace(/,/g, '');
        const range = /(\d+)\s*(?:to|[-–—])\s*(\d+)\s*(?:of|\/)\s*(\d+)/i.exec(hint);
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
            const link = primaryLink(row);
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
        const resume = nav.next && (!sort || /^Sort by chapter \(desc\)$/i.test(sort)) ? resumeAt() : 0;
        if (!nav.next || resume) {
            if (!resume && expectedTotal !== null && expectedTotal !== chapters.length)
                return error('The chapter list is incomplete. Please refresh.');
            return done({info, chapters: ascending ? [...chapters].reverse() : chapters,
                resume, total: expectedTotal ?? chapters.length});
        }
        if (expected >= 500) return error('Comix returned too many chapter pages.');
        lastFirst = first;
        expected++;
        nav.next.click();
        return wait('chapter page ' + expected, 125);
    }

    const pages = makePageWindow(wait, done);
    let pageCount = 0, pendingCount = 0, countSince = 0, verifiedControls = false;
    const pageNumber = el => Number((attr(el, 'aria-label').match(/^Go to page (\d+)$/i) || [])[1]);
    function reader() {
        const root = one('.rpage');
        const main = root && one('.rpage-main', root);
        if (!main || attr(root, 'aria-busy') === 'true' || attr(main, 'aria-busy') === 'true') return wait('reader');
        const controls = root.querySelectorAll('.rpage-progress__seg[aria-label]');
        const strip = main.classList.contains('rpage-main--long-strip');
        const holders = strip ? main.querySelectorAll('.rpage-page[data-page]') : null;
        const total = controls.length || holders?.length;
        // Both normal and right-to-left progress bars have a fast path.
        const button = n => {
            if (pageNumber(controls[n - 1]) === n) return controls[n - 1];
            if (pageNumber(controls[controls.length - n]) === n) return controls[controls.length - n];
            for (const element of controls) if (pageNumber(element) === n) return element;
        };
        if (!total) return wait('page count');
        if (total > 5000) return error('The chapter is too long to open.');
        // A virtual strip can mount just a few page holders. Trust its
        // progress bar only after seeing every number from 1 to the total.
        if (strip && holders.length > total) return wait('complete page list');
        if (!pageCount) {
            // A strip resumed near the end can contain just pages 8–11
            // before the controls arrive. Its four slots are not a total.
            const seen = controls.length ? null : new Set();
            for (const slot of holders || main.querySelectorAll('.rpage-page[data-page]')) {
                if (slot.closest('noscript, [hidden], .ad, .ads')) continue;
                const n = Number(attr(slot, 'data-page'));
                if (n > total) return wait('complete page list');
                if (seen) {
                    if (!Number.isInteger(n) || n < 1 || seen.has(n)) return wait('complete page list');
                    seen.add(n);
                }
            }
        }
        if (controls.length && !verifiedControls) {
            const numbers = new Set();
            for (const control of controls) {
                const n = pageNumber(control);
                if (!(n >= 1 && n <= total) || numbers.has(n)) return wait('page count');
                numbers.add(n);
            }
            verifiedControls = true;
        }
        // The progress bar can mount after the first few preview images.
        // Only use a control-free strip once its size has settled.
        if (!controls.length) {
            if (pendingCount !== total) {
                pendingCount = total;
                countSince = Date.now();
                return wait('page count', 125);
            }
            if (Date.now() - countSince < 350) return wait('page count', 125);
        } else if (!button(total)) return wait('page count');
        if (pageCount && total !== pageCount)
            return error('The reader page count changed. Please reopen this chapter.');
        pageCount = total;
        // A long strip can contain hundreds of empty slots. Only inspect
        // images that the reader has actually mounted in those slots.
        for (const img of main.querySelectorAll('img.rpage-page__img, .rpage-page[data-page] img[alt^="Page "]')) {
            if (img.closest('noscript, [hidden], .ad, .ads')) continue;
            const holder = img.closest('.rpage-page[data-page]');
            if (!holder || !main.contains(holder)) continue;
            const n = Number(attr(holder, 'data-page'));
            if (!Number.isInteger(n) || n < 1 || n > total || pages.collected(img, n)) continue;
            const label = /^Page\s+(\d+)$/i.exec(attr(img, 'alt'));
            if (label ? Number(label[1]) !== n : !img.classList.contains('rpage-page__img')) continue;
            const url = image(img);
            if (url === null) return error('Unrecognized page address on page ' + n + '.');
            if (url) pages.record(img, n, url);
        }
        return pages.advance(total, () => pageNumber(one('.rpage-progress__seg.is-active', root)), n => {
            const control = button(n);
            if (control) {
                if (!enabled(control)) return false;
                control.click();
            } else {
                const slot = one('.rpage-page[data-page="' + n + '"]', main);
                if (!slot?.scrollIntoView) return false;
                slot.scrollIntoView({block: 'center'});
            }
        });
    }

    return () => {
        const failure = txt('.error-state__message, .rpage-error, .mpage-error, .app-error');
        if (pending) return finish(pending);
        if (failure) return finish(error(failure.slice(0, 170)));
        if (options.action === 'catalog') return catalog();
        if (options.action === 'series') return finish(series());
        if (options.action === 'reader') return reader();
        return error('Unknown operation.');
    };
}
