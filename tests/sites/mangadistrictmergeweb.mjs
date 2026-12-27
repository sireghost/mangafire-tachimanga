import assert from 'node:assert/strict';
import { test } from 'node:test';
import { fixture, makeBrowser } from './browser.mjs';

const open = makeBrowser('mangadistrictmergeweb');
const catalog = fixture('district', 'catalog');
const series = fixture('district', 'series');
const reader = fixture('district', 'reader');
const path = '/series/river/';
const chapter = path + 'chapter-9-5/';

test('MangaDistrict Merge catalog gets lazy artwork, ignores duplicate and off-site cards, and locates numeric pagination', () => {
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

test('MangaDistrict Merge distinguishes a valid empty search, an unfinished catalog and an access notice', () => {
    const page = open('catalog', '<html><body><main></main></body></html>', '/');
    assert.equal(page.step().state, 'wait');
    page.document.querySelector('main').textContent = 'No matches found. Try a different search.';
    assert.deepEqual(page.step(), { state: 'done', items: [], next: false });
    const protectedPage = '<html><body><form class="post-password-form"></form></body></html>';
    assert.match(open('reader', protectedPage, chapter).step().message, /access/);
});

test('MangaDistrict Merge details and chapters keep dates, decimal and duplicate releases, and real group labels', () => {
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

test('MangaDistrict Merge never returns a truncated chapter list', () => {
    const partial = series.replace('/series/river/chapter-9-alt/', '/series/wrong/chapter-9-alt/');
    const page = open('series', partial, path);
    assert.equal(page.step().state, 'wait');
    page.document.querySelector('[href*="wrong"]').setAttribute('href', '/series/river/chapter-9-alt/');
    assert.equal(page.step().chapters.length, 4);
});

test('MangaDistrict Merge reader preserves page order, excludes banners and waits for missing images', () => {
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

test('MangaDistrict Merge checks the volume total, paged style and numbered page gaps', () => {
    const subset = series.replace('<div class="mtp-ch">', '<ol class="mtp-ch-list" data-count="9"></ol><div class="mtp-ch">');
    assert.equal(open('series', subset, path).step().state, 'wait');
    const broken = reader.replace('id="image-1"', 'id="image-3"');
    assert.equal(open('reader', broken, chapter).step().state, 'wait');
    const pager = '<select id="single-pager">' + '<option></option>'.repeat(9) + '</select>';
    assert.match(open('reader', reader.replace('</body>', pager + '</body>'), chapter).step().message, /List style/);
});
