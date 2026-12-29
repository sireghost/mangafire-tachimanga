import assert from 'node:assert/strict';
import { test } from 'node:test';
import { fixture, makeBrowser } from './browser.mjs';
import { madaraCases } from './madara-cases.mjs';

export function districtBrowserTests(slug) {
    const open = makeBrowser(slug);
    const catalog = fixture('district', 'catalog');
    const series = fixture('district', 'series');
    const reader = fixture('district', 'reader');
    const path = '/series/river/';
    const chapter = path + 'chapter-9-5/';
    madaraCases(open, slug, path, chapter, series, reader);

    test(slug + ' catalog gets lazy artwork, ignores duplicate and off-site cards, and locates numeric pagination', () => {
        const page = open('catalog', catalog, '/series/');
        const result = page.install();
        assert.equal(result.state, 'done');
        assert.equal(result.next, true);
        assert.deepEqual(result.items.map(x => x.title), ['Other', 'The River']);
        assert.equal(result.items[1].url, path);
        assert.equal(result.items[1].cover, 'https://cdn.mangadistrict.com/thumbnail/river.webp');
        assert.deepEqual(page.next(), result);
        const last = catalog.replace('class="current">1', 'class="current">2');
        assert.equal(open('catalog', last, '/series/page/2/', { page: 2 }).step().next, false);
    });

    test(slug + ' distinguishes a valid empty search, an unfinished catalog and an access notice', () => {
        const page = open('catalog', '<html><body><main></main></body></html>', '/');
        assert.equal(page.step().state, 'wait');
        page.document.querySelector('main').textContent = 'No matches found. Try a different search.';
        assert.deepEqual(page.step(), { state: 'done', items: [], next: false });
        const protectedPage = '<html><body><form class="post-password-form"></form></body></html>';
        assert.match(open('reader', protectedPage, chapter).step().message, /access/);
    });

    test(slug + ' details and chapters keep dates, decimal and duplicate releases, and real group labels', () => {
        const result = open('series', series, path).step();
        assert.equal(result.state, 'done');
        assert.deepEqual(result.info, {
            url: path, title: 'The River', cover: 'https://cdn.mangadistrict.com/thumbnail/river.webp',
            author: 'Writer A', artist: 'Painter B, Artist C', description: 'First line.\n\nSecond paragraph.',
            genres: 'Adventure, Manhwa', status: 'Completed'
        });
        assert.deepEqual(result.chapters.map(x => x.name), ['Chapter 9.5', 'Chapter 9', 'Chapter 9', 'Chapter 0']);
        assert.equal(result.chapters[0].date, '2024-02-29');
        assert.equal(result.chapters[0].scanlator, '');
        assert.equal(result.chapters[2].scanlator, 'Example Scans');
        const asc = series.replace('data-cur="desc"', 'data-cur="asc"');
        assert.equal(open('series', asc, path).step().chapters[0].name, 'Chapter 0');
        const info = open('series', series, path, { chapters: false }).step();
        assert.deepEqual(info.info, result.info);
        assert.ok(!('chapters' in info));
    });

    test(slug + ' supplies alternate names separately for the optional synopsis without including controls', () => {
        const names = 'The River · River, Run · 강';
        const html = series.replace('</h1>', '</h1><div class="mtp-alt"><p class="mtp-clamp-body">' +
            names + '</p><button>Read more</button></div>');
        const result = open('series', html, path, { chapters: false }).step();
        assert.equal(result.info.alternate, names);
        assert.equal(result.info.description, 'First line.\n\nSecond paragraph.');
    });

    if (slug === 'mangadistrictmergeweb') {
        test('Merge collects counted, complete editions on the first metadata read', () => {
            const options = {chapters: false, previewLimit: 4};
            for (const order of ['asc', 'desc']) {
                const html = series.replace('data-cur="desc"', 'data-cur="' + order + '"');
                const normal = open('series', html, path).step();
                const preview = open('series', html, path, options).step();
                assert.equal(preview.state, 'done');
                assert.deepEqual(preview.info, normal.info);
                assert.deepEqual(preview.chapterUrls, normal.chapters.map(row => row.url));
                assert.deepEqual(preview.chapterNames, normal.chapters.map(row => row.name));
                assert.deepEqual(preview.chapterDates, normal.chapters.map(row => row.date));
                assert.deepEqual(preview.chapterGroups, normal.chapters.map(row => row.scanlator));
                assert.ok(!('chapters' in preview));
            }
        });

        test('Merge never waits for a preview or reuses incomplete and ambiguous releases', () => {
            const expected = open('series', series, path, {chapters: false}).step();
            const options = {chapters: false, previewLimit: 4};
            for (const edit of [
                page => page.document.querySelector('#mtp-chapters').remove(),
                page => page.document.querySelector('#mtp-chapters').setAttribute('aria-busy', 'true'),
                page => page.document.querySelector('.mtp-count').remove(),
                page => page.document.querySelector('.mtp-count').textContent = '0',
                page => page.document.querySelector('.mtp-count').textContent = '3',
                page => page.document.querySelector('.mtp-count').textContent = 'Showing 1–4 of 8',
                page => page.document.querySelector('.mtp-ch').remove(),
                page => page.document.querySelector('.mtp-ch-a').setAttribute('href', '/series/wrong/1/'),
                page => page.document.querySelector('.mtp-ch-a').setAttribute('href', path + 'chapter-9/'),
                page => page.document.querySelector('.mtp-ch-a').remove(),
                page => page.options.previewLimit = 3,
            ]) {
                const page = open('series', series, path, options);
                edit(page);
                assert.deepEqual(page.step(), expected, edit.toString());
            }
        });
    }

    test(slug + ' never returns a truncated chapter list', () => {
        const partial = series.replace('/series/river/chapter-9-alt/', '/series/wrong/chapter-9-alt/');
        const page = open('series', partial, path);
        assert.equal(page.step().state, 'wait');
        page.document.querySelector('[href*="wrong"]').setAttribute('href', '/series/river/chapter-9-alt/');
        assert.equal(page.step().chapters.length, 4);
    });

    test(slug + ' accepts a nested volume inside this series only', () => {
        const page = open('series', series, path);
        const anchor = page.document.querySelector('[href*="9-alt"]');
        const nested = path + 'v1/chapter-9-alt/';
        anchor.setAttribute('href', nested);
        assert.equal(page.step().chapters[2].url, nested);
        for (const bad of ['/series/river-next/v1/chapter-9-alt/', path + 'v1//ch/', path + 'v1/%2fch/',
            path + 'v1/../chapter-9-alt/', path + 'v1/%2E%2e/chapter-9-alt/?read=1']) {
            anchor.setAttribute('href', bad);
            assert.equal(page.step().state, 'wait');
        }
    });

    test(slug + ' honors cover quality when a thumbnail, srcset and full cover compete', () => {
        const cdn = 'https://cdn.mangadistrict.com/thumbnail/';
        const small = cdn + 'river.webp';
        const full = cdn + 'river-full.webp';
        const attributes = ' data-default-src="' + small + '" data-mature-static="' + full + '"' +
            ' data-srcset="' + cdn + 'river-350.webp 350w, ' + cdn + 'river-700.webp 700w"';
        for (const fullCovers of [true, false]) {
            const page = open('catalog', catalog, '/series/', { fullCovers });
            const card = page.document.querySelector('img[data-default-src]').closest('.page-item-detail');
            const duplicate = card.cloneNode(true);
            duplicate.querySelector('.item-thumb').innerHTML = '<img' + attributes + '>';
            card.after(duplicate);
            const results = page.step().items;
            assert.equal(results.length, 2);
            assert.equal(results[1].cover, fullCovers ? full : small);
            const detail = open('series', series, path, { fullCovers });
            const cover = detail.document.createElement('div');
            cover.className = 'mtp-cover';
            cover.innerHTML = '<img' + attributes + '>';
            detail.document.body.append(cover);
            assert.equal(detail.step().info.cover, fullCovers ? full : small);
            cover.querySelector('img').setAttribute('data-mature-static', 'https://unrelated.example/bogus.webp');
            assert.equal(detail.step().info.cover, fullCovers ? cdn + 'river-700.webp' : small);
        }
    });

    test(slug + ' reads explicit image candidates and rejects placeholders without guessing a URL', () => {
        const page = open('reader', reader, chapter);
        const image = page.document.querySelector('#image-1');
        image.removeAttribute('data-src');
        image.setAttribute('data-srcset', '/page-small.webp 1x, /page.webp?crop=0,30 2x');
        assert.equal(page.step().pages[1], 'https://mangadistrict.com/page.webp?crop=0,30');
        image.setAttribute('data-srcset', '/placeholder.jpg 1x, data:image/png;base64,blank 2x');
        assert.equal(page.step().state, 'wait');
    });

    test(slug + ' reader preserves page order, excludes banners and waits for missing images', () => {
        const expected = [
            'https://cdn.mangadistrict.com/images/first.jpg',
            'https://cdn.mangadistrict.com/images/second.webp?a=1&b=2',
            'https://cdn.mangadistrict.com/images/third.png'
        ];
        const page = open('reader', reader, chapter);
        assert.deepEqual(page.step(), { state: 'done', pages: expected });
        const image = page.document.querySelector('#image-1');
        image.removeAttribute('data-src');
        assert.equal(page.step().state, 'wait');
        image.setAttribute('data-src', expected[1]);
        assert.deepEqual(page.step().pages, expected);
    });

    test(slug + ' checks the volume total, paged style and numbered page gaps', () => {
        const subset = series.replace('<div class="mtp-ch">', '<ol class="mtp-ch-list" data-count="9"></ol><div class="mtp-ch">');
        assert.equal(open('series', subset, path).step().state, 'wait');
        const broken = reader.replace('id="image-1"', 'id="image-3"');
        assert.equal(open('reader', broken, chapter).step().state, 'wait');
        const pager = '<select id="single-pager">' + '<option></option>'.repeat(9) + '</select>';
        assert.match(open('reader', reader.replace('</body>', pager + '</body>'), chapter).step().message, /List style/);
    });
}
