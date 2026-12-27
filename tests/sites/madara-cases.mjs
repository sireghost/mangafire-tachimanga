import assert from 'node:assert/strict';
import { test } from 'node:test';

/** Shared release and reader checks for all three Madara packages. */
export function madaraCases(open, slug, path, chapter, series, reader) {
    const toon = slug === 'toongodweb';
    const listSelector = toon ? '.listing-chapters_wrap' : '#mtp-chapters';
    const countSelector = toon ? '.post-content_item:nth-child(5) .summary-content' : '.mtp-count';
    const rowSelector = toon ? '.wp-manga-chapter' : '.mtp-ch';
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
