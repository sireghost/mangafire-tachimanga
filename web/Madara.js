// MangaDistrict uses its own title page. ToonGod uses Madara's detail and search layouts.
function makeSiteReader(options, dom) {
    'use strict';
    const {one, all, text, txt, attr, unique, wait, done, error, path, image, poster, betterCover} = dom;
    const toon = options.series === 'webtoon';
    const prefix = '/' + options.series + '/';
    const clean = s => s.replace(/\/+$/, '') + '/';
    const series = value => value.startsWith(prefix) && /^[^/?#]+\/?$/.test(value.slice(prefix.length));
    let chapterCounter = null;
    let pendingRows = -1, pendingSince = 0;
    const fullCover = url => options.fullCovers !== false && toon
        ? url.replace(/-\d+x\d+(?=\.(?:jpe?g|png|webp)(?:[?#]|$))/i, '') : url;

    function aliases(value) {
        // Some ToonGod cards pair a romanization with Hangul using a comma.
        // Ordinary commas are also common within a single title.
        return unique(value.split(/\s+\/\s+/).flatMap(name => {
            const pair = /^([^가-힣]+),\s+([가-힣].*)$/.exec(name);
            return pair && /[A-Za-z]/.test(pair[1]) ? [pair[1], pair[2]] : [name];
        }));
    }

    function credits(root) {
        const fields = {};
        // A related title can repeat the same credit markup below the book.
        // Prefer the book's own credit block where the theme supplies one.
        const block = root === document && one(toon ? '.summary_content' : '.mtp-credits');
        const selector = '.mtp-credit, .post-content_item';
        const scoped = block && all(selector, block);
        for (const row of scoped?.length ? scoped : all(selector, root)) {
            const key = txt('dt, .summary-heading', row).toLowerCase().replace(/[^a-z]/g, '');
            const value = one('dd, .summary-content', row);
            if (root === document && key === 'chapters') chapterCounter = value;
            if (key && value) fields[key] = unique(all('a', value).map(text)).join(', ') || text(value);
        }
        return fields;
    }

    function synopsis(fields, title) {
        const body = one('.mtp-summary .mtp-clamp-body, .summary__content') || one('.description-summary');
        const paragraphs = [];
        if (body) {
            const parts = all('p, h2, h3', body);
            for (const el of parts) {
                const value = text(el);
                if (!value) continue;
                if (el.tagName !== 'P') {
                    if (toon && /^(?:similar (?:manhwas?|webtoons?|titles?)|update of|recommendations)/i.test(value)) break;
                    continue;
                }
                // ToonGod appends search links, related series and social links
                // to the same block as the author's synopsis.
                if (toon && (/\b(?:manhwa|webtoon|manga)\s+also known as\b/i.test(value) ||
                    /^(?:read the latest (?:manhwa|webtoon|manga)|browse more than \d|connect with toongod)/i.test(value))) break;
                paragraphs.push(value);
            }
            if (!parts.length) paragraphs.push(text(body));
        }
        const other = fields.alternative || fields.alternativetitles;
        if (toon && options.showAliases && other && other !== title && !/^(?:n\/a|none|[-–—])$/i.test(other)) {
            paragraphs.push('Alternative titles\n' + aliases(other).join('\n'));
        }
        return paragraphs.filter(Boolean).join('\n\n');
    }

    function catalog() {
        const nav = one('.wp-pagenavi, .nav-links, .pagination');
        const current = nav && Number(txt('.current, [aria-current="page"]', nav));
        if (current && current !== options.page) return wait('catalog page ' + options.page);
        const rows = new Map();
        for (const card of all('.page-item-detail, .c-tabs-item__content')) {
            const link = one('.post-title a[href], a.post-title[href]', card) ||
                one('.item-thumb a[href], .tab-thumb a[href], a.item-thumb[href], a.tab-thumb[href]', card);
            const url = path(link);
            if (!series(url)) continue;
            const pic = all('.item-thumb img, .tab-thumb img', card).find(el => !el.closest('noscript')) || one('img', card);
            const title = text(link) || attr(link, 'title') || attr(pic, 'alt');
            if (title) {
                const key = clean(url);
                const candidate = image(pic, options.fullCovers !== false);
                const existing = rows.get(key);
                if (existing) {
                    existing.cover = betterCover(existing.cover, candidate);
                    if (toon && options.matchAliases) {
                        const other = credits(card).alternative;
                        if (other) existing.aliases = unique([...(existing.aliases || []), ...aliases(other)]);
                    }
                    continue;
                }
                const item = {url: key, title, cover: candidate};
                if (toon && options.matchAliases) {
                    const other = credits(card).alternative;
                    if (other) item.aliases = aliases(other);
                }
                rows.set(key, item);
            }
        }
        let next = false;
        if (nav) {
            next = all('a[href]', nav).some(a => Number(text(a)) === options.page + 1 ||
                /(?:^|\s)(?:nextpostslink|next)(?:\s|$)/.test(attr(a, 'class')));
        }
        if (!rows.size) {
            const main = one('.c-page-content, .c-tabs, .site-content, main') || document.body;
            if (/no (?:posts?|results?|mangas?|titles?|comics?|matches|series) (?:were |was )?(?:found|available)|nothing found|doesn.t match|did not match|couldn.t find|there is no|no content|no matches/i.test(text(main)) ||
                one('.no-results, .no-result, .no-posts, .not-found, .c-tabs-item__content-empty', main))
                return done({items: [], next: false});
            return wait('catalog');
        }
        for (const item of rows.values()) item.cover = fullCover(item.cover);
        return done({items: [...rows.values()], next});
    }

    function info(fields) {
        const currentPath = clean(location.pathname);
        const title = text(one('h1.mtp-title') || one('.post-title h1') || one('h1'));
        if (!title || !series(location.pathname)) return null;
        fields = fields || credits(document);
        const description = synopsis(fields, title);
        const genres = unique(all('.mtp-genres .mtp-chip, .genres-content a').map(text)).join(', ');
        const primary = image(one('.mtp-cover img, .summary_image img'), options.fullCovers !== false);
        const meta = poster(attr(one('meta[property="og:image"]'), 'content'));
        const cover = fullCover(toon ? betterCover(primary, meta) : primary || meta);
        const details = {
            url: currentPath, title, cover, description,
            author: fields.author || fields.authors || '',
            artist: fields.artist || fields.artists || '',
            status: txt('.mtp-status') || fields.status || '',
            genres: genres || fields.genres || fields.genre || ''
        };
        if (!toon) {
            const alternate = txt('.mtp-alt .mtp-clamp-body') || fields.alternative || fields.alternativetitles;
            if (alternate) details.alternate = alternate;
        }
        return details;
    }

    function chapters(previewLimit = 0) {
        const list = one('#mtp-chapters') || one('.listing-chapters_wrap') || one('.page-content-listing');
        if (!list || attr(list, 'aria-busy') === 'true') return wait('chapter list');
        // Read a live counter while the list loads. Re-read all metadata only
        // once the rows arrive, so delayed author, cover and title changes win.
        const header = txt('.mtp-count', list);
        const fields = !header && !chapterCounter?.isConnected ? credits(document) : null;
        const count = (header || fields?.chapters || (chapterCounter?.isConnected ? text(chapterCounter) : ''))
            .replace(/,/g, '').replace(/^(?:(?:total\s+)?(?:chapters?|releases?)|total)\s*[:：]\s*/i, '');
        // A visible range can be smaller than the full list. Read the total,
        // including when the site only supplies a parenthesized count.
        const advertised = /^(?:(?:showing\s+)?(?:\d+\s*(?:[-–—]|to)\s*)?\d+\s*(?:of|\/)\s*)?(\d+)(?:\s+(?:chapters?|releases?))?$/i.exec(count)
            || /^(?:chapters?|releases?)\s*\((\d+)\)$/i.exec(count);
        let byVolume = 0;
        for (const node of list.querySelectorAll('.mtp-ch-list[data-count]'))
            byVolume += Number(attr(node, 'data-count')) || 0;
        const expected = Math.max(byVolume, Number(advertised?.[1]) || 0);
        const nodes = list.querySelectorAll('.mtp-ch, .wp-manga-chapter');
        // A search must not wait for chapters. Only take an already complete,
        // explicitly counted list whose size matches the visible rows.
        if (previewLimit && (!advertised || !expected || expected > previewLimit ||
            Number(advertised[1]) !== expected || expected !== nodes.length)) return wait('chapter list');
        const incomplete = size => wait('chapter list (' + size + ' of ' + expected + ')', 200);
        // During loading there is no need to read each link, date and group
        // until there are enough rows. Check the unique count again afterward.
        if (expected > nodes.length) return incomplete(nodes.length);
        if (!expected && nodes.length) {
            // Some pages insert the count and rows in separate renders.
            if (pendingRows !== nodes.length) {
                pendingRows = nodes.length;
                pendingSince = Date.now();
            }
            if (Date.now() - pendingSince < 200) return wait('chapter list', 100);
        }
        const details = info(fields);
        if (!details) return wait('details');
        const releases = new Map();
        for (const row of nodes) {
            const link = one('a.mtp-ch-a[href]', row) || one('a[href]', row);
            const url = path(link);
            if (!url.startsWith(details.url)) return wait('chapter links');
            const rest = url.slice(details.url.length);
            if (!/^[^/?#]+(?:\/[^/?#]+)*\/?$/.test(rest) || /%(?:2f|5c|2e)/i.test(rest)) return wait('chapter links');
            const name = txt('.mtp-ch-nm', link) || text(link);
            if (!name) return wait('chapter names');
            const stamp = one('time, .chapter-release-date', row);
            const date = attr(stamp, 'datetime') || (stamp && attr(one('a[title]', stamp), 'title')) || text(stamp);
            const scanlator = txt('.chapter-scanlator, .mtp-ch-group, .chapter-translator', row);
            const address = clean(url);
            releases.set(address, {url: address, name, date, scanlator});
        }
        if (expected > releases.size) return incomplete(releases.size);
        if (!expected && releases.size && releases.size < options.savedCount) {
            if (Date.now() - pendingSince < 2500) return wait('saved chapter list', 200);
            return error('The website did not return the full saved chapter list. Please retry.');
        }
        if (!releases.size && advertised?.[1] !== '0' && !/no chapters|no releases/i.test(text(list))) return wait('chapter list');
        const rows = [...releases.values()];
        if (attr(list, 'data-cur') === 'asc' || (toon && ascending(rows))) rows.reverse();
        if (previewLimit) {
            // Same compact columns as the direct parser. Do not retain the DOM.
            return done({info: details, chapterUrls: rows.map(row => row.url),
                chapterNames: rows.map(row => row.name), chapterDates: rows.map(row => row.date),
                chapterGroups: rows.map(row => row.scanlator)});
        }
        return done({info: details, chapters: rows});
    }

    // The change-order control can reverse the site's list. Require a fully
    // numbered ascending list so specials and season resets keep their order.
    function ascending(rows) {
        if (rows.length < 2) return false;
        let previous = -1;
        let first = -1;
        for (const {name} of rows) {
            const m = /^Chapter\s+(\d+(?:\.\d+)?)\b/i.exec(name);
            if (!m || Number(m[1]) < previous) return false;
            previous = Number(m[1]);
            if (first === -1) first = previous;
        }
        return previous > first;
    }

    function reader() {
        const omitted = 'noscript, .ads, .ad, [hidden]';
        const active = selector => all(selector).find(node => !node.closest(omitted));
        const root = active('.reading-content') || active('#reading-content');
        if (!root || attr(root, 'aria-busy') === 'true') return wait('reader');
        const pages = [];
        for (const img of root.querySelectorAll('.page-break, .page-break img, img.wp-manga-chapter-img, img[id^="image-"]')) {
            if (img.closest(omitted) || attr(img, 'id') === 'image-99999') continue;
            if (attr(img, 'aria-busy') === 'true') return wait('page ' + (pages.length + 1));
            if (img.tagName !== 'IMG') {
                // A noscript fallback can arrive before the real image. A missing
                // last page has no following page number to expose the gap.
                if (img.firstElementChild?.tagName !== 'IMG' &&
                    !all('img, .ads, .ad, [hidden]', img).some(node => !node.closest('noscript')))
                    return wait('page ' + (pages.length + 1));
                continue;
            }
            const id = /^image-(\d+)$/.exec(attr(img, 'id'));
            if (!id && !img.classList.contains('wp-manga-chapter-img') && !img.closest('.page-break')) continue;
            const src = image(img);
            if (src === null) return error('Unrecognized page address on page ' + (pages.length + 1) + '.');
            if (!src) return wait('page ' + (pages.length + 1));
            if (/\/assets\/publication\/media\/image\//.test(src)) continue;
            if (id && Number(id[1]) !== pages.length) return wait('complete page sequence');
            pages.push(src);
        }
        const pager = active('#single-pager');
        if (pager && all('option', pager).length > pages.length)
            return error('The website returned a single page. Select List style in WebView and try again.');
        if (!pages.length) return wait('page images');
        return done({pages});
    }

    return () => {
        if (one('.chapter-protected, form.post-password-form, .chapter-login-required'))
            return error('This chapter requires access on the website.');
        if (options.action === 'catalog') return catalog();
        if (options.action === 'series') {
            if (options.chapters) return chapters();
            if (!toon && options.previewLimit > 0) {
                const preview = chapters(options.previewLimit);
                if (preview.state === 'done') return preview;
            }
            const details = info();
            return details ? done({info: details}) : wait('details');
        }
        if (options.action === 'reader') return reader();
        return error('Unknown operation.');
    };
}
