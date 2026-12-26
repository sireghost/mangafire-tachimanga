// Offline DOM tests use the code exported from the signed extension. No live
// requests, third-party accounts or downloaded manga pages are required.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { pathToFileURL } from 'node:url';
import { createContext, Script } from 'node:vm';

const { parseHTML } = await import(pathToFileURL(process.argv[2]).href);
const source = JSON.parse(readFileSync('build/webview-test.json', 'utf8'));
const next = new Script(source.next);
const base = 'https://mangafire.to';
const series = '/title/abc-example';
const poster = 'https://s.mfcdn.nl/images/poster/example.webp?mf_cover=1.6.3';
const posterThumb = 'https://s.mfcdn.nl/images/poster/example@100.webp';

function fixture(html, options = {}) {
    const { document, Event } = parseHTML('<html><head><title>Example</title></head><body>' + html + '</body></html>');
    let time = Date.UTC(2026, 11, 25);
    const location = new URL(series, base);
    const window = {};
    const env = createContext({ document, window, location, MouseEvent: Event, Date: { now: () => time } });
    const config = { ...JSON.parse(source.options), ...options };
    const start = new Script(source.start.replace(source.options, () => JSON.stringify(config)));
    let installed = false;
    const step = () => {
        time += 250;
        // LinkeDOM does not implement HTMLAnchorElement.pathname.
        for (const a of document.querySelectorAll('a[href]')) a.pathname = new URL(a.href, base).pathname;
        const value = (installed ? next : start).runInContext(env);
        installed = !!value;
        return value ? JSON.parse(value) : null;
    };
    function run(max = 35) {
        let value;
        for (let i = 0; i < max; i++) {
            value = step();
            if (value && value.state !== 'wait') return value;
        }
        assert.fail('Unexpected stall at ' + JSON.stringify(value));
    }
    return { document, location, step, run };
}

const header = '<div class="hero"><img class="hero__img" src="' + poster + '">' +
    '<h1 class="hero__title">Example</h1><div class="hero__badges"><span class="badge">' +
    '<span class="badge__dot"></span>Releasing</span></div><div class="hero__credits">' +
    '<a href="/browse?authors=1">An Author</a><a href="/browse?artists=2">An Artist</a></div></div>' +
    '<div class="synopsis__text">A story.</div><div class="chip-group">' +
    '<span class="chip-group__label">Genres</span><a class="chip">Action</a></div>';

test('catalog upgrades MangaFire poster thumbnails to full-size cache-busted covers', () => {
    const card = '<a href="' + series + '"><img src="' + posterThumb + '"><span class="manga-row__title">Example</span></a>';
    const { run } = fixture('<section class="results"><span class="results__count">35 titles</span>' +
        card + card + '<nav class="pagination"><button aria-current="page">1</button><button>2</button></nav>' +
        '</section><a href="/title/another">Outside the catalog</a>', { action: 'catalog' });
    const result = run();
    assert.deepEqual(result.items, [{ url: series, title: 'Example', cover: poster }]);
    assert.equal(result.next, true);
});

test('catalog ignores a placeholder when a lazy poster attribute is present', () => {
    const card = '<a href="' + series + '"><img src="/images/placeholder.webp" ' +
        'data-src="' + posterThumb + '"><span class="manga-row__title">Example</span></a>';
    const { run } = fixture('<section class="results"><span class="results__count">1 titles</span>' +
        card + '</section>', { action: 'catalog' });
    assert.deepEqual(run().items, [{ url: series, title: 'Example', cover: poster }]);
});

test('no search results is a successful empty page, not an error or a loading screen', () => {
    const { run } = fixture('<div class="results"><span class="results__count">0 titles</span></div>', { action: 'catalog' });
    assert.deepEqual(run(), { state: 'done', items: [], next: false });
});

test('series metadata is independent of chapter loading', () => {
    const { info } = fixture(header, { chapters: false }).run();
    assert.equal(info.author, 'An Author');
    assert.equal(info.artist, 'An Artist');
    assert.equal(info.status, 'Releasing');
    assert.equal(info.description, 'A story.');
    assert.equal(info.genres, 'Action');
});

function library(count, previous = []) {
    const f = fixture(header + '<section class="chapters"><div class="chapters__toolbar">' +
        '<button aria-label="Language: English"><span class="dropdown__value">English</span></button></div>' +
        '<div id="rows"></div><nav class="pagination"></nav></section>', { previous });
    const doc = f.document;
    const visited = [];
    function setPage(number) {
        visited.push(number);
        let rows = '';
        for (let i = (number - 1) * 20; i < Math.min(number * 20, count); i++) {
            rows += '<div class="chapter"><a class="chapter__num" href="' + series + '/chapter/x' + i + '">' +
                '<img class="flag" src="https://flagcdn.com/w40/gb.png"><span class="chapter__label">Ch. ' +
                (count - i) + '</span></a><span class="chapter__time">Yesterday</span></div>';
        }
        doc.querySelector('#rows').innerHTML = rows;
        const nav = doc.querySelector('nav');
        nav.innerHTML = '<button aria-current="page">' + number + '</button>';
        if (number * 20 < count) {
            const button = doc.createElement('button');
            if (number % 2) button.textContent = String(number + 1);
            else button.setAttribute('aria-label', 'Next page');
            button.addEventListener('click', () => setPage(number + 1));
            nav.appendChild(button);
        }
    }
    setPage(1);
    return { ...f, visited };
}

test('2,455 chapter releases across 123 pages arrive once and in source order', () => {
    const fixture = library(2455);
    const { chapters } = fixture.run(300);
    assert.equal(fixture.visited.length, 123);
    assert.equal(chapters.length, 2455);
    assert.ok(chapters.every((ch, index) => ch.url === series + '/chapter/x' + index));
});

test('incremental refresh checks 20 contiguous links before reusing a tail', () => {
    const existing = Array.from({ length: 60 }, (_, i) => series + '/chapter/x' + i);
    const same = library(60, existing);
    assert.equal(same.run().resume, 20);
    assert.deepEqual(same.visited, [1]);
    existing[12] = series + '/chapter/changed';
    const changed = library(60, existing);
    assert.equal(changed.run().resume, 40);
    assert.deepEqual(changed.visited, [1, 2]);
});

test('language filter selects the requested edition and restores the original preference', () => {
    const f = library(6);
    const chooser = f.document.querySelector('.chapters__toolbar button');
    const value = chooser.querySelector('span');
    value.textContent = 'All languages';
    const changes = [];
    chooser.addEventListener('click', () => {
        chooser.setAttribute('aria-expanded', 'true');
        for (const name of ['All languages', 'English', 'French']) {
            const item = f.document.createElement('button');
            item.setAttribute('role', 'option');
            item.textContent = name;
            item.addEventListener('mousedown', () => {
                changes.push(name);
                value.textContent = name;
                chooser.setAttribute('aria-expanded', 'false');
                for (const opt of chooser.parentElement.querySelectorAll('[role=option]')) opt.remove();
            });
            chooser.parentElement.appendChild(item);
        }
    });
    assert.equal(f.run().chapters.length, 6);
    assert.deepEqual(changes, ['English', 'All languages']);
});

for (const length of [1, 20, 97, 150]) {
    test('lazy reader returns every one of ' + length + ' pages in numeric order', () => {
        const f = fixture('<main class="reader"><div id="images"></div><div id="progress"></div></main>', { action: 'reader' });
        const img = i => 'https://o48.mfcdn1.xyz/mf/page-' + i + '.webp';
        function show(page) {
            let html = '';
            for (let i = Math.min(length, page + 4); i >= Math.max(1, page - 4); i--) {
                html += '<img class="reader-page__image" alt="Page ' + i + '" src="' + img(i) + '">';
            }
            f.document.querySelector('#images').innerHTML = html;
        }
        for (let i = 1; i <= length; i++) {
            const button = f.document.createElement('button');
            button.className = 'reader-progress__segment';
            button.setAttribute('aria-label', 'Page ' + i + ' of ' + length);
            button.setAttribute('data-label', i);
            button.addEventListener('click', () => show(i));
            f.document.querySelector('#progress').appendChild(button);
        }
        show(1);
        const result = f.run(45);
        assert.deepEqual(result.pages, Array.from({ length }, (_, i) => img(i + 1)));
    });
}

test('never returns a partial set when the site omits an image', () => {
    const f = fixture('<main class="reader"><img class="reader-page__image" alt="Page 1" src="https://s.mfcdn.nl/1">' +
        '<button class="reader-progress__segment" aria-label="Page 1 of 3" data-label="1"></button></main>', { action: 'reader' });
    for (let i = 0; i < 10; i++) assert.equal(f.step().state, 'wait');
});

test('refusals and rate limits are reported without another request', () => {
    for (const status of ['403', '429']) {
        const value = fixture('<p class="error-state__code">' + status + '</p>').run();
        assert.equal(value.state, 'error');
        assert.ok(value.message.includes(status));
    }
});

test('the bridge does not install on another origin', () => {
    const f = fixture(header, { chapters: false });
    f.location.hostname = 'invalid.example';
    assert.equal(f.step(), null);
});
