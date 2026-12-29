import assert from 'node:assert/strict';
import { test } from 'node:test';

/** Shared release and reader checks for all three Madara packages. */
export function madaraCases(open, slug, path, chapter, series, reader) {
    const toon = slug === 'toongodweb';
    const listSelector = toon ? '.listing-chapters_wrap' : '#mtp-chapters';
    const countSelector = toon ? '.post-content_item:nth-child(5) .summary-content' : '.mtp-count';
    const rowSelector = toon ? '.wp-manga-chapter' : '.mtp-ch';
    test(slug + ' prefers the actual cover to an AVIF loading image', () => {
        const page = open('series', series, path);
        const expected = page.document.querySelector('meta[property="og:image"]').getAttribute('content');
        const art = page.document.createElement('div');
        art.className = toon ? 'summary_image' : 'mtp-cover';
        art.innerHTML = '<img data-original="/loading.avif?preview=1" src="/placeholder.avif">';
        page.document.body.prepend(art);
        assert.equal(page.step().info.cover, expected);
    });
    test(slug + ' checks a visible range against the complete release count', () => {
        const page = open('series', series, path);
        const count = page.document.querySelector(countSelector);
        for (const text of ['4 of 6', '4 / 6 chapters', 'Showing 1–4 of 6 releases', 'Chapters (6)',
            'Total chapters: 6', 'Releases: 1–4 of 6', 'Chapters：6', 'Total: 6 releases']) {
            count.textContent = text;
            assert.match(page.step().progress, /4 of 6/);
        }
        count.textContent = 'Showing 1–4 of 4 chapters';
        assert.equal(page.step().chapters.length, 4);
    });
    test(slug + ' keeps the series title, creator credits and own list when other widgets share the layout', () => {
        const expected = open('series', series, path).step();
        const page = open('series', series, path);
        const document = page.document;
        const banner = document.createElement('header');
        banner.innerHTML = '<h1>Browse</h1>';
        document.body.prepend(banner);
        const widget = document.createElement('aside');
        const row = document.querySelector(toon ? '.post-content_item:nth-child(2)' : '.mtp-credit').cloneNode(true);
        row.querySelector(toon ? '.summary-content' : 'dd').textContent = 'Another writer';
        widget.appendChild(row);
        document.body.appendChild(widget);
        assert.deepEqual(page.step(), expected);
    });

    test(slug + ' accepts a linked catalog heading but skips unrelated links', () => {
        const page = open('catalog', '<div class="page-item-detail"><a href="/unrelated/">Extra</a>' +
            '<a class="post-title" href="' + path + '">Test</a></div>', '/');
        assert.deepEqual(page.step().items.map(item => item.url), [path]);
    });

    test(slug + ' reports the number of the rejected page promptly', () => {
        const page = open('reader', reader, chapter);
        const image = page.document.querySelector('#image-0');
        image.outerHTML = '<img id="image-0" data-src="https://bad.invalid/wrong.webp">';
        assert.match(page.step().message, /page 1/);
    });
    test(slug + ' follows numbered images after a class change without accepting unrelated images', () => {
        const page = open('reader', reader, chapter);
        const expected = page.step().pages;
        const slot = page.document.querySelector('.page-break');
        slot.className = 'new-slot';
        slot.innerHTML = '<img id="image-0" class="new-image" data-lazy-srcset="' +
            expected[0] + ' 700w, https://bad.invalid/other.webp 800w">' +
            '<img id="image-promo" src="/promo.webp"><img src="/banner.webp">';
        assert.deepEqual(page.step().pages, expected);
        slot.querySelector('img').id = 'image-4';
        assert.equal(page.step().state, 'wait');
    });

    test(slug + ' recovers catalog images with lazy responsive alternatives and keeps size preferences', () => {
        const markup = '<div class="page-item-detail"><div class="item-thumb">' +
            '<img src="/placeholder.jpg" data-original-srcset="/small.webp 180w, /big.webp 950w"></div>' +
            '<div class="post-title"><a href="' + path + '">Test</a></div></div>';
        for (const fullCovers of [true, false]) {
            const page = open('catalog', markup, '/', {fullCovers});
            assert.equal(page.step().items[0].cover, page.location.origin + (fullCovers ? '/big.webp' : '/small.webp'));
        }
    });
    test(slug + ' treats an unmarked image as 1x and preserves commas in its URL', () => {
        const full = '/page.webp?crop=0,30';
        const small = '/preview.webp';
        const page = open('reader', reader, chapter);
        const expected = page.step().pages;
        const origin = page.location.origin;
        for (const choices of [
            full, small + ' .75x, ' + full, full + ', ' + small + ' .5x',
            'data:image/gif;base64,blank, ' + full + ', https://bad.invalid/ad.webp 4x',
            '/bad.webp 4x 8x, /empty.webp 0w, ' + full + ', /overflow.webp 1e500x',
        ]) {
            page.document.querySelector('#image-0').outerHTML = '<img id="image-0" data-srcset="' +
                choices + '" src="/small.webp">';
            assert.deepEqual(page.step().pages, [origin + full, ...expected.slice(1)], choices);
        }
        const card = choices => '<div class="page-item-detail"><div class="item-thumb">' +
            '<img src="/placeholder.jpg" data-srcset="' + choices + '"></div>' +
            '<div class="post-title"><a href="' + path + '">Test</a></div></div>';
        const low = choices => open('catalog', card(choices), '/', {fullCovers: false}).step().items[0].cover;
        assert.equal(low(small + ', ' + full + ' 2x'), origin + small);
        assert.equal(low(small + ' .75x, ' + full + ' 1x'), origin + small);
    });
    test(slug + ' checks the selected catalog page before accepting stale results', () => {
        const base = toon ? '/webtoon/' : '/series/';
        const page = open('catalog', '<html><body><div class="page-item-detail"><div class="post-title">' +
            '<a href="' + base + 'a/">First</a></div></div>' +
            '<div class="wp-pagenavi"><span class="current">1</span></div></body></html>', '/page/2/', {page: 2});
        assert.equal(page.step().state, 'wait');
        page.document.querySelector('.current').textContent = '2';
        page.document.querySelector('.post-title > a').textContent = 'Second';
        assert.equal(page.step().items[0].title, 'Second');
    });
    test(slug + ' reads the largest page in a picture and preserves an explicit lazy original', () => {
        const page = open('reader', reader, chapter);
        const origin = toon ? 'https://i.tngcdn.com' : 'https://cdn.mangadistrict.com';
        const expected = page.step().pages;
        const small = origin + '/tiny.webp';
        const full = origin + '/page.webp?crop=0,30';
        page.document.querySelector('#image-0').outerHTML =
            '<picture><source media="print" srcset="' + origin + '/print.jpg 9x">' +
            '<source type="image/webp" data-srcset="' + small + ' 1x, ' + full + ' 2x">' +
            '<img id="image-0" class="wp-manga-chapter-img" src="' + small + '"></picture>';
        assert.deepEqual(page.step().pages, [full, ...expected.slice(1)]);
        page.document.querySelector('#image-0').setAttribute('data-src', expected[0]);
        assert.deepEqual(page.step().pages, expected);
    });
    test(slug + ' uses the active reader and pager when a hidden layout is also present', () => {
        const expected = open('reader', reader, chapter).step().pages;
        const hidden = '<section hidden><div class="reading-content"></div>' +
            '<select id="single-pager">' + '<option></option>'.repeat(9) + '</select></section>';
        const page = open('reader', reader.replace('<body>', '<body>' + hidden), chapter);
        assert.deepEqual(page.step().pages, expected);
        const template = page.document.querySelector('section[hidden]');
        template.firstElementChild.remove();
        assert.deepEqual(page.step().pages, expected);
        template.removeAttribute('hidden');
        assert.match(page.step().message, /List style/);
    });
    test(slug + ' waits for a trailing image slot and ignores hidden and advertising slots', () => {
        const page = open('reader', reader, chapter);
        const container = page.document.querySelector('.reading-content');
        const expected = page.step().pages;
        const slot = page.document.createElement('div');
        slot.className = 'page-break';
        slot.innerHTML = '<div class="loader"></div>';
        container.appendChild(slot);
        assert.equal(page.step().state, 'wait');
        slot.setAttribute('hidden', '');
        assert.deepEqual(page.step().pages, expected);
        slot.removeAttribute('hidden');
        slot.className += ' ad';
        assert.deepEqual(page.step().pages, expected);
        slot.classList.remove('ad');
        slot.innerHTML = '<img id="image-3" class="wp-manga-chapter-img" data-src="/chapter/4.webp">';
        container.setAttribute('aria-busy', 'true');
        assert.equal(page.step().state, 'wait');
        container.setAttribute('aria-busy', 'false');
        assert.deepEqual(page.step().pages, [...expected, page.location.origin + '/chapter/4.webp']);
        page.document.querySelector('#image-0').closest('.page-break').remove();
        assert.equal(page.step().state, 'wait');
    });

    test(slug + ' waits for a live last page when only a noscript fallback is present', () => {
        const page = open('reader', reader, chapter);
        const expected = page.step().pages;
        const slot = page.document.createElement('div');
        slot.className = 'page-break';
        slot.innerHTML = '<noscript><img id="image-3" src="/fallback.webp"></noscript>';
        page.document.querySelector('.reading-content').appendChild(slot);
        assert.equal(page.step().state, 'wait');
        slot.innerHTML += '<picture><img id="image-3" data-src="/final.webp"></picture>';
        assert.deepEqual(page.step().pages, [...expected, page.location.origin + '/final.webp']);
    });

    test(slug + ' waits while a page or its slot is still loading', () => {
        const page = open('reader', reader, chapter);
        const expected = page.step().pages;
        const img = page.document.querySelector('#image-1');
        for (const node of [img, img.closest('.page-break')]) {
            node.setAttribute('aria-busy', 'true');
            assert.equal(page.step().state, 'wait');
            node.setAttribute('aria-busy', 'false');
            assert.deepEqual(page.step().pages, expected);
        }
    });

    test(slug + ' uses fresh counts, credits and metadata after a delayed list', () => {
        const page = open('series', series, path);
        const list = page.document.querySelector(listSelector);
        const count = page.document.querySelector(countSelector);
        count.textContent = '5 Chapters';
        assert.match(page.step().progress, /4 of 5/);
        page.document.querySelector('h1').textContent = 'Updated Name';
        page.document.querySelector(toon ? '.post-content_item:nth-child(2) a' : '.mtp-credit dd a').textContent = 'New Writer';
        const replacement = count.cloneNode(true);
        replacement.textContent = '4';
        count.replaceWith(replacement);
        list.setAttribute('aria-busy', 'true');
        assert.equal(page.step().state, 'wait');
        list.removeAttribute('aria-busy');
        const result = page.step();
        assert.equal(result.chapters.length, 4);
        assert.equal(result.info.title, 'Updated Name');
        assert.ok(result.info.author.startsWith('New Writer'));
    });

    test(slug + ' uncounted lists settle and never discard broken rows or known history', () => {
        const page = open('series', series, path, {savedCount: 4});
        page.document.querySelector(countSelector).remove();
        const row = page.document.querySelector(rowSelector);
        const link = row.querySelector('a');
        const href = link.getAttribute('href');
        assert.equal(page.step().state, 'wait');
        page.advance(250);
        assert.equal(page.step().chapters.length, 4);
        link.setAttribute('href', '/different/series/chapter-1/');
        assert.equal(page.step().state, 'wait');
        link.setAttribute('href', href);
        assert.equal(page.step().chapters.length, 4);
        row.remove();
        assert.equal(page.step().state, 'wait');
        page.advance(2700);
        assert.match(page.step().message, /full saved chapter list/);
    });
}
