import assert from 'node:assert/strict';
import { test } from 'node:test';
import { fixture, makeBrowser } from './browser.mjs';
import { madaraCases } from './madara-cases.mjs';

const open = makeBrowser('toongodweb');
const archive = fixture('toongod', 'archive');
const listing = fixture('toongod', 'search');
const series = fixture('toongod', 'series');
const reader = fixture('toongod', 'reader');
const path = '/webtoon/winter-traveler/';
const chapter = path + 'chapter-7/';
const cover = 'https://www.toongod.org/wp-content/uploads/2021/03/winter';
madaraCases(open, 'toongodweb', path, chapter, series, reader);

test('ToonGod uses both card formats, prefers large covers and handles the final page', () => {
    const first = open('catalog', archive, '/webtoons/').install();
    assert.equal(first.next, true);
    assert.deepEqual(first.items.map(i => i.url), [path, '/webtoon/second-abbaac/']);
    assert.equal(first.items[0].cover, cover + '.webp');
    const lite = open('catalog', archive, '/webtoons/', { fullCovers: false }).step();
    assert.equal(lite.items[0].cover, cover + '-350x476.webp');
    const results = open('catalog', listing, '/?s=winter', { matchAliases: true }).step();
    assert.equal(results.next, false);
    assert.equal(results.items[1].cover, first.items[0].cover);
    assert.deepEqual(results.items[1].aliases, ['The Winter Wanderer', '겨울 나그네']);
    const last = archive.replace(/<a class="page larger"[\s\S]+?<\/div>/, '<a href="/webtoons/page/117/">117</a></div>')
        .replace('aria-current="page">1', 'aria-current="page">118');
    assert.equal(open('catalog', last, '/webtoons/page/118/', { page: 118 }).step().next, false);
});

test('ToonGod combines aliases on duplicate cards and picks the requested cover size in either order', () => {
    for (const fullCovers of [true, false]) {
        const page = open('catalog', listing, '/', { fullCovers, matchAliases: true });
        const card = page.document.querySelector('img[width="193"]').closest('.c-tabs-item__content');
        const duplicate = card.cloneNode(true);
        duplicate.querySelector('.tab-thumb').innerHTML = '<img src="' + cover + '-updated.webp">';
        duplicate.querySelector('.mg_alternative .summary-content').textContent = 'Snow and Ice / 겨울 나그네';
        card.after(duplicate);
        for (const reverse of [false, true]) {
            if (reverse) card.before(duplicate);
            const result = page.step();
            assert.equal(result.items.length, 2);
            assert.equal(result.items[1].cover, cover + (fullCovers ? '-updated.webp' : '-193x278.webp'));
            assert.deepEqual(result.items[1].aliases.sort(), ['Snow and Ice', 'The Winter Wanderer', '겨울 나그네']);
        }
    }
});

test('ToonGod reads the site’s explicit empty-state notice and waits if the catalog is not rendered', () => {
    const blank = '<html><body><main></main></body></html>';
    const page = open('catalog', blank, '/?s=missing');
    assert.equal(page.step().state, 'wait');
    page.document.querySelector('main').innerHTML = '<div class="no-results not-found">No matches found. Try a different search...</div>';
    assert.deepEqual(page.step(), { state: 'done', items: [], next: false });
});

test('ToonGod splits a paired romanization and Hangul but keeps commas inside titles', () => {
    const extended = 'Snow, Wind and Ice / Gyeoul nageune, 겨울 나그네 / 겨울, 봄';
    const original = 'The Winter Wanderer / 겨울 나그네';
    const expected = ['Snow, Wind and Ice', 'Gyeoul nageune', '겨울 나그네', '겨울, 봄'];
    const list = open('catalog', listing.replace(original, extended), '/?s=winter', { matchAliases: true }).step();
    assert.deepEqual(list.items[1].aliases, expected);
    const details = open('series', series.replace(original, extended), path, { showAliases: true }).step();
    assert.ok(details.info.description.endsWith(expected.join('\n')));
});

test('ToonGod relies on the filtered pager even when the document title reports a different total', () => {
    const nav = '<div class="wp-pagenavi"><span class="pages">Page 3 of 3</span>' +
        '<a class="previouspostslink" href="/page/2/">Previous</a><a href="/page/2/">2</a>' +
        '<span class="current" aria-current="page">3</span></div>';
    const final = listing.replace('<title>Search</title>', '<title>Search | Page 3 of 118 | ToonGod</title>')
        .replace('</body>', nav + '</body>');
    const last = open('catalog', final, '/page/3/?s=&release=2025', { page: 3 }).step();
    assert.equal(last.items.length, 2);
    assert.equal(last.next, false);
});

test('ToonGod separates synopsis paragraphs from promotional copy, social links and recommendations', () => {
    const data = open('series', series, path).step();
    assert.deepEqual(data.info, {
        url: path, title: 'Winter Traveler', cover: cover + '.webp', status: 'OnGoing',
        author: 'Writer A, Writer B', artist: 'Artist C', genres: 'Action, Adventure, Fantasy',
        description: 'A traveler crosses the river.\n\nWill the ice hold?'
    });
    const details = open('series', series, path, { chapters: false, fullCovers: false, showAliases: true }).step();
    assert.equal(details.info.cover, cover + '-193x278.webp');
    assert.equal(details.info.description, data.info.description + '\n\nAlternative titles\nThe Winter Wanderer\n겨울 나그네');
    assert.ok(!('chapters' in details));
    assert.deepEqual(data.chapters.map(c => c.date), ['7 hours ago', '12 Dec 2026', '9 May 2024', '12 Mar 2021']);
    assert.deepEqual(data.chapters.map(c => c.name), ['Chapter 7', 'Chapter 6.5 - Notice', 'Chapter 6 - Season 2', 'Chapter 0']);
});

test('ToonGod waits for the full advertised count even when the chapter block is lazy', () => {
    const page = open('series', series, path);
    const list = page.document.querySelector('.listing-chapters_wrap ul');
    const ch = list.lastElementChild;
    ch.remove();
    assert.match(page.step().progress, /3 of 4/);
    list.appendChild(ch);
    assert.equal(page.step().chapters.length, 4);
    ch.querySelector('a').setAttribute('href', '/webtoon/other/chapter-1/');
    assert.equal(page.step().state, 'wait');
});

test('ToonGod restores newest first without reordering specials or truncating on an END label', () => {
    const view = open('series', series.replace('Chapter 6.5 - Notice', 'Chapter 6.5 - END'), path);
    const list = view.document.querySelector('.listing-chapters_wrap ul');
    const reversed = [...list.children].reverse();
    list.replaceChildren(...reversed);
    assert.deepEqual(view.step().chapters.map(c => c.name), [
        'Chapter 7', 'Chapter 6.5 - END', 'Chapter 6 - Season 2', 'Chapter 0'
    ]);
    list.querySelector('a').textContent = 'Special 1';
    assert.equal(view.step().chapters[0].name, 'Special 1');
});

test('ToonGod keeps separate group releases but ignores a repeated chapter link', () => {
    const view = open('series', series, path);
    const list = view.document.querySelector('.listing-chapters_wrap ul');
    const a = list.firstElementChild;
    const b = list.children[1];
    const clone = a.cloneNode(true);
    b.replaceWith(clone);
    assert.match(view.step().progress, /3 of 4/);
    clone.querySelector('a').setAttribute('href', path + 'chapter-7-alt/');
    for (const [node, group] of [[a, 'Group A'], [clone, 'Group B']]) {
        const label = view.document.createElement('span');
        label.className = 'chapter-scanlator';
        label.textContent = group;
        node.append(label);
    }
    const releases = view.step().chapters;
    assert.equal(releases.length, 4);
    assert.deepEqual(releases.slice(0, 2).map(row => [row.name, row.scanlator]),
        [['Chapter 7', 'Group A'], ['Chapter 7', 'Group B']]);
    assert.equal(releases[2].scanlator, '');
});

for (const n of [167, 204, 241, 1001]) {
    test('ToonGod keeps every chapter when rendering a list of ' + n, () => {
        const rows = Array.from({ length: n }, (_, i) => {
            const num = n - i - 1;
            return '<li class="wp-manga-chapter"><a href="' + path + 'chapter-' + num + '/">Chapter ' + num +
                '</a><span class="chapter-release-date"><i>3 Dec 2025</i></span></li>';
        }).join('');
        const html = series.replace('> 4 </div>', '> ' + n.toLocaleString('en-US') + ' </div>')
            .replace(/<ul class="main version-chap no-volumn">[\s\S]*?<\/ul>/, '<ul>' + rows + '</ul>');
        const result = open('series', html, path).step();
        assert.equal(result.state, 'done');
        assert.equal(result.chapters.length, n);
        assert.equal(result.chapters[0].name, 'Chapter ' + (n - 1));
        assert.equal(result.chapters.at(-1).name, 'Chapter 0');
        assert.equal(new Set(result.chapters.map(c => c.url)).size, n);
    });
}

test('ToonGod ignores ads, noscript duplicates and site logos while keeping genuine lazy images', () => {
    const page = open('reader', reader, chapter);
    const links = ['001.webp', '002.jpg', '003.webp'].map(file => 'https://i.tngcdn.com/example/story/' + file);
    assert.deepEqual(page.step().pages, links);
    const image = page.document.querySelector('#image-1');
    image.removeAttribute('data-src');
    assert.equal(page.step().state, 'wait');
    image.setAttribute('data-src', links[1]);
    assert.deepEqual(page.step().pages, links);
    image.remove();
    assert.equal(page.step().state, 'wait');
    const clipped = open('reader', reader, chapter);
    clipped.document.querySelector('#image-0').remove();
    assert.equal(clipped.step().state, 'wait');
});

test('ToonGod supports observed chapter lengths and image formats', () => {
    for (const [count, ext] of [[7,'jpg'], [10,'webp'], [14,'webp'], [20,'webp'], [23,'webp'], [90,'png']]) {
        const images = Array.from({ length: count }, (_, n) =>
            '<div class="page-break no-gaps"><img class="wp-manga-chapter-img" id="image-' + n +
            '" data-src="https://i.tngcdn.com/example/test/' + String(n + 1).padStart(3, '0') + '.' + ext + '"></div>').join('');
        const html = '<html><body><div class="reading-content">' + images + '</div></body></html>';
        const result = open('reader', html, chapter).step();
        assert.equal(result.pages.length, count);
        assert.ok(result.pages.at(-1).endsWith('/' + String(count).padStart(3, '0') + '.' + ext));
    }
});
