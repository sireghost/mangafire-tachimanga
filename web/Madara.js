// MangaDistrict uses its own title page. ToonGod uses Madara's detail and search layouts.
function makeSiteReader(options, dom) {
    'use strict';
    const {one, all, text, txt, attr, unique, wait, done, error, absolute, path, image} = dom;
    const toon = options.series === 'webtoon';
    const prefix = '/' + options.series + '/';
    const clean = s => s.replace(/\/+$/, '') + '/';
    const series = value => value.startsWith(prefix) && /^[^/?#]+\/?$/.test(value.slice(prefix.length));
    let cachedInfo = null;
    let cachedInfoPath = '';
    const fullCover = url => options.fullCovers !== false && toon
        ? url.replace(/-\d+x\d+(?=\.(?:jpe?g|png|webp)(?:[?#]|$))/i, '') : url;
    // Search pages can render the same title more than once. Keep a later
    // full-size candidate when the first card only supplied a WordPress
    // thumbnail, while preserving the first non-empty URL for equal-sized
    // variants.
    const betterCover = (current, candidate) => {
        if (!candidate) return current || '';
        if (!current) return candidate;
        const small = /-\d+x\d+(?=\.(?:jpe?g|png|webp)(?:[?#]|$))/i;
        return small.test(current) && !small.test(candidate) ? candidate : current;
    };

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
        for (const row of all('.mtp-credit, .post-content_item', root)) {
            const key = txt('dt, .summary-heading', row).toLowerCase().replace(/[^a-z]/g, '');
            const value = one('dd, .summary-content', row);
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
        const rows = new Map();
        for (const card of all('.page-item-detail, .c-tabs-item__content')) {
            const link = one('.post-title a[href]', card) || one('.item-thumb a[href], .tab-thumb a[href]', card);
            const url = path(link);
            if (!series(url)) continue;
            const pic = all('.item-thumb img, .tab-thumb img', card).find(el => !el.closest('noscript')) || one('img', card);
            const title = text(link) || attr(link, 'title') || attr(pic, 'alt');
            if (title) {
                const key = clean(url);
                const candidate = fullCover(image(pic, options.fullCovers !== false));
                const existing = rows.get(key);
                if (existing) {
                    existing.cover = betterCover(existing.cover, candidate);
                    if (toon && options.matchAliases) {
                        const other = credits(card).alternative;
                        if (other) existing.aliases = aliases([...(existing.aliases || []), ...aliases(other)].join(' / '));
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
        const nav = one('.wp-pagenavi, .nav-links, .pagination');
        let next = false;
        if (nav) {
            const current = Number(txt('.current, [aria-current="page"]', nav)) || options.page;
            next = all('a[href]', nav).some(a => Number(text(a)) === current + 1 ||
                /(?:^|\s)(?:nextpostslink|next)(?:\s|$)/.test(attr(a, 'class')));
        }
        if (!rows.size) {
            const main = one('.c-page-content, .c-tabs, .site-content, main') || document.body;
            if (/no (?:posts?|results?|mangas?|titles?|comics?|matches|series) (?:were |was )?(?:found|available)|nothing found|doesn.t match|did not match|couldn.t find|there is no|no content|no matches/i.test(text(main)) ||
                one('.no-results, .no-result, .no-posts, .not-found, .c-tabs-item__content-empty', main))
                return done({items: [], next: false});
            return wait('catalog');
        }
        return done({items: [...rows.values()], next});
    }

    function info() {
        const currentPath = clean(location.pathname);
        if (!options.chapters && cachedInfo && cachedInfoPath === currentPath) return cachedInfo;
        const title = txt('h1.mtp-title, .post-title h1, h1');
        if (!title || !series(location.pathname)) return null;
        const fields = credits(document);
        const description = synopsis(fields, title);
        const genres = unique(all('.mtp-genres .mtp-chip, .genres-content a').map(text)).join(', ');
        const poster = options.fullCovers !== false && absolute(attr(one('meta[property="og:image"]'), 'content'));
        const cover = poster || fullCover(image(one('.mtp-cover img, .summary_image img'), options.fullCovers !== false));
        const result = {count: fields.chapters || '', info: {
            url: currentPath, title, cover, description,
            author: fields.author || fields.authors || '',
            artist: fields.artist || fields.artists || '',
            status: txt('.mtp-status') || fields.status || '',
            genres: genres || fields.genres || fields.genre || ''
        }};
        if (!options.chapters) {
            cachedInfo = result;
            cachedInfoPath = currentPath;
        }
        return result;
    }

    function chapters() {
        const data = info();
        if (!data) return wait('details');
        if (!options.chapters) return done({info: data.info});
        const list = one('#mtp-chapters, .listing-chapters_wrap') || one('.page-content-listing');
        if (!list) return wait('chapter list');
        const count = (txt('.mtp-count', list) || data.count).replace(/,/g, '');
        const byVolume = all('.mtp-ch-list[data-count]', list)
            .reduce((n, node) => n + (Number(attr(node, 'data-count')) || 0), 0);
        const expected = Math.max(byVolume, Number(count) || 0);
        const nodes = all('.mtp-ch, li.wp-manga-chapter', list);
        const incomplete = size => wait('chapter list (' + size + ' of ' + expected + ')', 200);
        // During loading there is no need to read each link, date and group
        // until there are enough rows. Check the unique count again afterward.
        if (expected > nodes.length) return incomplete(nodes.length);
        const releases = new Map();
        for (const row of nodes) {
            const link = one('a.mtp-ch-a, a[href]', row);
            const url = path(link);
            if (!url.startsWith(data.info.url) || !/^[^/?#]+\/?$/.test(url.slice(data.info.url.length))) continue;
            const name = txt('.mtp-ch-nm', link) || text(link);
            if (!name) continue;
            const date = attr(one('time', row), 'datetime') || attr(one('.chapter-release-date a', row), 'title') ||
                txt('.chapter-release-date, time', row);
            const scanlator = txt('.chapter-scanlator, .mtp-ch-group, .chapter-translator', row);
            releases.set(clean(url), {url: clean(url), name, date, scanlator});
        }
        if (expected > releases.size) return incomplete(releases.size);
        if (!releases.size && count !== '0' && !/no chapters|no releases/i.test(text(list))) return wait('chapter list');
        const rows = [...releases.values()];
        if (attr(list, 'data-cur') === 'asc' || (toon && ascending(rows))) rows.reverse();
        return done({info: data.info, chapters: rows});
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
        const root = one('.reading-content');
        if (!root) return wait('reader');
        const pages = [];
        let previous = null;
        for (const img of all('.page-break img, img.wp-manga-chapter-img', root)) {
            if (img.closest('noscript, .ads, .ad, [hidden]') || attr(img, 'id') === 'image-99999') continue;
            const src = image(img);
            if (!src) return wait('page ' + (pages.length + 1));
            if (/\/assets\/publication\/media\/image\//.test(src)) continue;
            const id = /^image-(\d+)$/.exec(attr(img, 'id'));
            if (id && ((previous !== null && Number(id[1]) !== previous + 1) ||
                (toon && pages.length === 0 && Number(id[1]) !== 0))) return wait('complete page sequence');
            previous = id ? Number(id[1]) : null;
            pages.push(src);
        }
        const pager = one('#single-pager');
        if (pager && all('option', pager).length > pages.length)
            return error('The website returned a single page. Select List style in WebView and try again.');
        if (!pages.length) return wait('page images');
        return done({pages});
    }

    return () => {
        if (one('.chapter-protected, form.post-password-form, .chapter-login-required'))
            return error('This chapter requires access on the website.');
        if (options.action === 'catalog') return catalog();
        if (options.action === 'series') return chapters();
        if (options.action === 'reader') return reader();
        return error('Unknown operation.');
    };
}
