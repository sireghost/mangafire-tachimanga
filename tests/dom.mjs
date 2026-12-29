// Offline DOM tests use the code exported from the signed extension. No live
// requests, third-party accounts or downloaded manga pages are required.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { pathToFileURL } from 'node:url';
import { createContext, Script } from 'node:vm';
import { checkReaderTiming } from './sites/reader-window.mjs';

const { parseHTML } = await import(pathToFileURL(process.argv[2]).href);
const source = JSON.parse(readFileSync('build/webview-test.json', 'utf8'));
const baseline = JSON.parse(readFileSync('build/v168-scripts.json', 'utf8'));
const base = 'https://mangafire.to';
const series = '/title/abc-example';
const poster = 'https://mfcdn.nl/images/poster/example.webp?mf_cover=1.6.13';
const posterThumb = 'https://s.mfcdn.nl/images/poster/example@100.webp';

function fixture(html, options = {}, bridge = source) {
    const { document, Event } = parseHTML('<html><head><title>Example</title></head><body>' + html + '</body></html>');
    let time = Date.UTC(2026, 11, 25);
    const location = new URL(series, base);
    const window = {};
    const env = createContext({ document, window, location, URL, MouseEvent: Event, Date: { now: () => time } });
    const config = { ...JSON.parse(bridge.options), ...options };
    const start = new Script(bridge.start.replace(bridge.options, () => JSON.stringify(config)));
    const next = new Script(bridge.next);
    let installed = false;
    const step = (ms = 250) => {
        time += ms;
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

test('catalog chooses the largest MangaFire poster from srcset', () => {
    const card = '<a href="' + series + '"><img src="/images/placeholder.webp" ' +
        'srcset="https://s.mfcdn.nl/images/poster/different@100.webp 100w, ' +
            'https://s.mfcdn.nl/images/poster/example@400.webp 400w">' +
        '<span class="manga-row__title">Example</span></a>';
    const { run } = fixture('<section class="results"><span class="results__count">1 titles</span>' +
        card + '</section>', { action: 'catalog' });
    assert.deepEqual(run().items, [{ url: series, title: 'Example', cover: poster }]);
});

test('MangaFire accepts same-site absolute cards and alternative lazy poster attributes', () => {
    const root = 'https://mfcdn.nl/images/poster/';
    for (const key of ['data-lazy-srcset', 'data-original-srcset']) {
        const cards = ['https://other.invalid', base, 'https://mangafire.to@other.invalid'].map((origin, i) =>
            '<a href="' + origin + series + '" title="Card ' + i + '"><img src="/placeholder.png" ' +
            key + '="' + root + 'tiny.jpg 1x, ' + posterThumb + ' 2x, https://bad.invalid/ad.jpg 3x"></a>');
        const page = fixture('<div class="results">' + cards.join('') + '</div>', {action: 'catalog'});
        assert.deepEqual(page.run().items, [{url: series, title: 'Card 1', cover: poster}]);
    }
    const meta = url => fixture('<meta property="og:image" content="' + url + '">' +
        '<div class="hero"><h1>Example</h1></div>', {chapters: false}).run().info.cover;
    assert.equal(meta(posterThumb), poster);
    assert.equal(meta('https://other.invalid/images/poster/example.webp'), '');
    assert.equal(meta('/images/logo.png'), '');
});

test('a responsive poster wins over the small browser fallback even without an @ suffix', () => {
    const root = 'https://mfcdn.nl/images/poster/';
    const low = root + 'tiny.webp', high = root + 'large.webp';
    const variants = low + ' 180w, ' + high + ' 910w, https://other.invalid/fake.webp 1200w';
    const catalog = markup => fixture('<div class="results"><a href="' + series + '" title="Example">' +
        markup + '</a></div>', {action: 'catalog'}).run().items[0].cover.split('?')[0];
    assert.equal(catalog('<img src="' + low + '" srcset="' + variants + '">'), high);
    assert.equal(catalog('<picture><source srcset="' + variants + '"><img src="' + low + '"></picture>'), high);
    assert.equal(catalog('<img src="' + low + '" data-original="' + root + 'art.webp" srcset="' +
        variants + '">'), root + 'art.webp');
    assert.equal(catalog('<img src="' + low + '" data-srcset="data:image/gif;base64,blank 2x">'), low);
});

test('MangaFire does not turn empty srcset entries, loading icons or off-site artwork into covers', () => {
    function catalog(attributes) {
        const row = '<a href="' + series + '"><img ' + attributes + '>' +
            '<span class="manga-card__title">Example</span></a>';
        return fixture('<div class="results">' + row + '</div>', {action: 'catalog'}).run().items[0].cover;
    }
    assert.equal(catalog('src="" srcset=""'), '');
    assert.equal(catalog('src="/loading.gif" data-src="data:image/gif;base64,blank"'), '');
    assert.equal(catalog('data-original="/images/poster/placeholder.avif?size=2" src="' + posterThumb + '"'), poster);
    assert.equal(catalog('src="//bad.invalid/images/poster/fake.webp" data-src="' + posterThumb + '"'), poster);
    assert.equal(catalog('src="/covers/other.webp"'), base + '/covers/other.webp?mf_cover=1.6.13');
    assert.equal(catalog('srcset="' + posterThumb + ' 2x, https://mfcdn.nl/images/poster/other@50.webp 1x"'), poster);
    assert.equal(catalog('data-srcset="data:image/gif;base64,blank, ' + posterThumb +
        ', https://bad.invalid/advert.webp 9x"'), poster);
});

test('duplicate MangaFire cards keep the full poster in either order and refresh its cache parameter once', () => {
    const card = src => '<a href="' + series + '"><img src="' + src +
        '"><span class="manga-row__title">Example</span></a>';
    for (const rows of [[poster, '/loading.gif'], [poster, posterThumb.replace('example', 'stale')],
        [posterThumb.replace('example', 'stale'), poster]]) {
        const result = fixture('<div class="results">' + rows.map(card).join('') + '</div>', { action: 'catalog' }).run();
        assert.deepEqual(result.items, [{ url: series, title: 'Example', cover: poster }]);
    }
    const versioned = posterThumb + '?crop=40&amp;mf_cover=old&amp;mf_cover=twice#art';
    const updated = fixture(header.replace(poster, versioned), { chapters: false }).run().info.cover;
    const url = new URL(updated);
    assert.equal(url.host, 'mfcdn.nl');
    assert.equal(url.pathname, '/images/poster/example.webp');
    assert.equal(url.searchParams.get('crop'), '40');
    assert.deepEqual(url.searchParams.getAll('mf_cover'), ['1.6.13']);
});

test('no search results is a successful empty page, not an error or a loading screen', () => {
    const { run } = fixture('<div class="results"><span class="results__count">0 titles</span></div>', { action: 'catalog' });
    assert.deepEqual(run(), { state: 'done', items: [], next: false });
});

test('a changing catalog never returns stale results or a temporary empty state', () => {
    const f = fixture('<section class="results" aria-busy="true"><span class="results__count">0 titles</span>' +
        '</section>', { action: 'catalog' });
    assert.equal(f.step().state, 'wait');
    const root = f.document.querySelector('.results');
    root.setAttribute('aria-busy', 'false');
    root.innerHTML = '<span class="results__count"><span><strong>2,123</strong> titles</span></span>' +
        '<a href="' + series + '" class="manga-row"><span class="manga-row__title">Example</span></a>' +
        '<nav class="pagination"><button aria-current="page">1</button><button>2</button></nav>';
    assert.deepEqual(f.step().items, [{ url: series, title: 'Example', cover: '' }]);
});

test('series metadata is independent of chapter loading', () => {
    const { info } = fixture(header, { chapters: false }).run();
    assert.equal(info.author, 'An Author');
    assert.equal(info.artist, 'An Artist');
    assert.equal(info.status, 'Releasing');
    assert.equal(info.description, 'A story.');
    assert.equal(info.genres, 'Action');
    assert.equal(info.cover, poster);
});

test('alternative names are optional, preserve punctuation, and skip exact repeats', () => {
    const alt = '<button aria-label="Alternative titles"><span class="hero__alt-text">' +
        'Example / Blue, Grey / 겨울 / Blue, Grey / Writer/Artist</span></button>';
    const html = header.replace('</h1>', '</h1>' + alt);
    for (const showAliases of [false, true]) {
        const info = fixture(html, {chapters: false, showAliases}).run().info;
        assert.equal(info.description, 'A story.' + (showAliases ?
            '\n\nAlternative titles\nBlue, Grey\n겨울\nWriter/Artist' : ''));
    }
});

function library(count, previous = [], { busy, urlFor = i => series + '/chapter/x' + i, bridge,
    preferences = {}, release = () => ({}) } = {}) {
    const f = fixture(header + '<section class="chapters"><div class="chapters__toolbar">' +
        '<button aria-label="Language: English"><span class="dropdown__value">English</span></button></div>' +
        '<div id="rows" class="chapters__list"></div><nav class="pagination"></nav></section>',
        { previous, ...preferences }, bridge);
    const doc = f.document;
    const list = doc.querySelector('#rows');
    if (busy !== undefined) list.setAttribute('aria-busy', String(busy));
    const visited = [];
    function setPage(number) {
        visited.push(number);
        let rows = '';
        for (let i = (number - 1) * 20; i < Math.min(number * 20, count); i++) {
            const item = release(i);
            rows += '<div class="chapter"><a class="chapter__num" href="' + urlFor(i) + '">' +
                '<img class="flag" src="https://flagcdn.com/w40/gb.png"><span class="chapter__label">' +
                (item.label ?? 'Ch. ' + (count - i)) + '</span>' +
                (item.official ? '<span aria-label="Official"></span>' : '') +
                (item.volume ? '<span class="chapter__vol">' + item.volume + '</span>' : '') +
                (item.name ? '<span class="chapter__name">' + item.name + '</span>' : '') +
                '</a><span class="chapter__time">Yesterday</span></div>';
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
    return { ...f, visited, list, setPage };
}

test('a renamed chapter anchor keeps every release and ignores unrelated links', () => {
    const page = library(5, [], {busy: false});
    const rows = page.document.querySelectorAll('.chapter');
    const second = rows[1].querySelector('a');
    second.className = 'new-primary-link';
    const extra = page.document.createElement('a');
    extra.href = series + '/chapter/unrelated';
    extra.textContent = 'Discussion';
    rows[1].prepend(extra);
    assert.deepEqual(page.run().chapters.map(row => row.url),
        Array.from({length: 5}, (_, i) => series + '/chapter/x' + i));
});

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
    const result = changed.run();
    assert.equal(result.resume, 40);
    assert.deepEqual(result.chapters.slice(-20).map(ch => ch.url), existing.slice(20, 40));
    assert.deepEqual(changed.visited, [1, 2]);
});

test('new, removed and replaced releases join the old tail at the end of the last fetched page', () => {
    const old = Array.from({ length: 60 }, (_, i) => series + '/chapter/x' + i);
    for (const urls of [
        [series + '/chapter/new', ...old],
        old.slice(2),
        old.map((url, i) => i === 19 || i === 39 ? series + '/chapter/z' + i : url),
        old.map(url => url.replace('abc-example', 'abc-new-slug')),
    ]) {
        const f = library(urls.length, old, { busy: false, urlFor: i => urls[i] });
        const { chapters, resume } = f.run();
        const all = chapters.map(ch => ch.url).concat(resume ? old.slice(resume) : []);
        assert.deepEqual(all, urls);
    }
});

test('a ready page advances on its first check, but busy, stale and wrong-language rows wait', () => {
    const f = library(35, [], { busy: false });
    const first = f.list.innerHTML;
    assert.equal(f.step().progress, 'chapters 2');
    assert.deepEqual(f.visited, [1, 2]);
    const second = f.list.innerHTML;
    f.list.setAttribute('aria-busy', 'true');
    assert.equal(f.step().state, 'wait');
    f.list.innerHTML = first;
    f.list.setAttribute('aria-busy', 'false');
    assert.equal(f.step().state, 'wait');
    f.list.innerHTML = second.replace('gb.png', 'fr.png');
    assert.equal(f.step().state, 'wait');
    f.list.innerHTML = second;
    assert.equal(f.step().chapters.length, 35);
});

test('a stale library of only 20 releases cannot hide a new last page', () => {
    const old = Array.from({ length: 20 }, (_, i) => series + '/chapter/x' + i);
    const f = library(21, old, { busy: false });
    assert.equal(f.run().chapters.length, 21);
    assert.deepEqual(f.visited, [1, 2]);
});

test('a late chapter pager cannot truncate saved MangaFire history', () => {
    const f = library(42, [], { busy: false, preferences: {savedCount: 41} });
    const nav = f.document.querySelector('nav');
    const button = nav.lastElementChild;
    button.remove();
    assert.equal(f.step().state, 'wait');
    assert.equal(f.step(900).state, 'wait');
    nav.appendChild(button);
    assert.equal(f.run().chapters.length, 42);
    assert.deepEqual(f.visited, [1, 2, 3]);
    const single = library(20, [], { busy: false });
    assert.equal(single.step().state, 'wait');
    assert.equal(single.run().chapters.length, 20);
});

test('MangaFire rejects a repeated chapter link on the next page while keeping different releases', () => {
    const f = library(38, [], { busy: false, urlFor: i => series + '/chapter/x' + (i === 30 ? 6 : i) });
    assert.match(f.run().message, /moved|repeat/i);
});

test('release controls keep both by default and merge across a page boundary only on request', () => {
    const release = i => i === 19 || i === 20
        ? { label: 'Ch. 25.5', official: i === 20, volume: 'Vol 2' } : {};
    for (const mergeDuplicates of [false, true]) {
        for (const preferOfficial of [false, true]) {
            const { chapters } = library(42, [], { release, busy: false, preferences: {
                mergeDuplicates, preferOfficial
            } }).run();
            assert.equal(chapters.length, mergeDuplicates ? 41 : 42);
            assert.deepEqual(chapters.filter(ch => ch.number === 'Ch. 25.5').map(ch => ch.official),
                mergeDuplicates ? [preferOfficial] : [false, true]);
            assert.equal(chapters[18].number, 'Ch. 24');
            assert.equal(chapters.at(-1).number, 'Ch. 1');
        }
    }
});

test('merge keeps separate volumes, single releases, specials and decimal chapters', () => {
    const entries = [
        { label: 'Ch. 1', volume: 'Vol 2', official: true }, { label: 'Ch. 1', volume: 'Vol 1' },
        { label: 'Ch. 2', official: true }, { label: 'Ch. 2.5' },
        { label: 'Special 1' }, { label: 'Special 1', official: true },
        { label: 'Ch. 3', name: 'Bonus' }, { label: 'Ch. 3', official: true },
        { label: 'Ch. 4', official: true }, { label: 'Ch. 4' },
    ];
    const { chapters } = library(entries.length, [], { release: i => entries[i],
        preferences: { mergeDuplicates: true, preferOfficial: false } }).run();
    assert.equal(chapters.length, entries.length - 1);
    assert.ok(chapters.at(-1).url.endsWith('x9'));
    assert.equal(chapters[2].official, true);
});

test('volume mode includes labeled releases and falls back when a series has no labels', () => {
    const preferences = { preferVolumes: true };
    const release = i => i >= 20 ? { volume: 'Vol 1' } : {};
    const collected = library(32, [], { preferences, release }).run();
    assert.equal(collected.chapters.length, 12);
    assert.ok(collected.chapters.every(ch => ch.volume === 'Vol 1'));
    assert.equal(library(32, [], { preferences }).run().chapters.length, 32);
});

test('merged history can resume only against the filtered release order', () => {
    const preferences = { mergeDuplicates: true, preferOfficial: true };
    const release = i => ({ label: 'Ch. ' + (60 - Math.floor(i / 2)), official: i % 2 === 1 });
    const first = library(120, [], { preferences, release }).run().chapters;
    const old = first.map(row => row.url);
    assert.equal(old.length, 60);
    const f = library(120, old, { preferences, release });
    const update = f.run();
    assert.equal(update.resume, 20);
    assert.deepEqual(f.visited, [1, 2]);
    assert.deepEqual(update.chapters.concat(first.slice(update.resume)), first);
});

function dropdown(f, button, initial, choices) {
    const value = button.querySelector('span');
    const changes = [];
    value.textContent = initial;
    button.addEventListener('click', () => {
        if (button.getAttribute('aria-expanded') === 'true') {
            button.setAttribute('aria-expanded', 'false');
            for (const opt of button.parentElement.querySelectorAll('[role=option]')) opt.remove();
            return;
        }
        button.setAttribute('aria-expanded', 'true');
        for (const name of choices) {
            const item = f.document.createElement('button');
            item.setAttribute('role', 'option');
            item.textContent = name;
            item.addEventListener('mousedown', () => {
                changes.push(name);
                value.textContent = name;
                button.setAttribute('aria-expanded', 'false');
                for (const opt of button.parentElement.querySelectorAll('[role=option]')) opt.remove();
            });
            button.parentElement.appendChild(item);
        }
    });
    return changes;
}

function addType(f, initial, values = ['All types', 'Official', 'Unofficial']) {
    const type = f.document.createElement('div');
    type.innerHTML = '<button aria-label="Chapter type: ' + initial + '"><span class="dropdown__value"></span></button>';
    f.document.querySelector('.chapters__toolbar').appendChild(type);
    return dropdown(f, type.querySelector('button'), initial, values);
}

test('language filter selects the requested edition and restores the original preference', () => {
    const f = library(6);
    const changes = dropdown(f, f.document.querySelector('.chapters__toolbar button'),
        'All languages', ['All languages', 'English', 'French']);
    assert.equal(f.run().chapters.length, 6);
    assert.deepEqual(changes, ['English', 'All languages']);
});

test('a language that mounts after the first menu option can still be selected', () => {
    const f = library(6, [], {busy: false});
    const button = f.document.querySelector('.chapters__toolbar button');
    const changes = dropdown(f, button, 'French', ['French', 'English']);
    let delayed;
    button.addEventListener('click', () => {
        if (delayed) return;
        delayed = button.parentElement.querySelectorAll('[role=option]')[1];
        delayed.remove();
    });
    assert.equal(f.step().state, 'wait');
    assert.equal(f.step(250).state, 'wait');
    button.parentElement.appendChild(delayed);
    assert.equal(f.run().chapters.length, 6);
    assert.deepEqual(changes, ['English', 'French']);
});

test('the chapter type can change before its old rows have been replaced', () => {
    const f = library(9, [], {busy: false});
    for (const row of Array.from(f.list.children).slice(2)) row.remove();
    const changes = addType(f, 'Official');
    assert.equal(f.step().state, 'wait');
    assert.equal(f.step(350).state, 'wait');
    assert.deepEqual(changes, ['All types']);
    f.setPage(1);
    assert.equal(f.run().chapters.length, 9);
    assert.deepEqual(changes, ['All types', 'Official']);
});

test('a toolbar remount during restoration does not lose either selection', () => {
    const f = library(5, [], {busy: false});
    const toolbar = f.document.querySelector('.chapters__toolbar');
    const language = toolbar.querySelector('button');
    const lang = dropdown(f, language, 'French', ['English', 'French']);
    const type = addType(f, 'Unofficial');
    for (let i = 0; i < 10 && type.length < 2; i++) assert.equal(f.step().state, 'wait');
    assert.deepEqual(type, ['All types', 'Unofficial']);
    language.remove();
    assert.equal(f.step(100).state, 'wait');
    toolbar.prepend(language);
    assert.equal(f.run().chapters.length, 5);
    assert.deepEqual(lang, ['English', 'French']);
});

test('both chapter types stay available when the site remembers a single edition', () => {
    for (const type of ['Official', 'Unofficial', 'All types']) {
        const f = library(42, [], {busy: false, release: i => ({official: i % 2 === 0})});
        const lang = dropdown(f, f.document.querySelector('.chapters__toolbar button'), 'French', ['English', 'French']);
        const changes = addType(f, type);
        const result = f.run();
        assert.equal(result.chapters.length, 42);
        assert.equal(result.chapters.filter(c => c.official).length, 21);
        assert.deepEqual(lang, ['English', 'French']);
        assert.deepEqual(changes, type === 'All types' ? [] : ['All types', type]);
    }
});

test('a later chapter error restores the site type and a missing All types option stops the update', () => {
    const urls = i => series + '/chapter/x' + (i === 21 ? 9 : i);
    const f = library(44, [], {busy: false, urlFor: urls});
    const changes = addType(f, 'Unofficial');
    assert.match(f.run().message, /moved between pages/);
    assert.deepEqual(changes, ['All types', 'Unofficial']);
    const incomplete = library(4);
    addType(incomplete, 'Official', ['Official', 'Unofficial']);
    assert.match(incomplete.run().message, /All types/);
    const filtered = library(1);
    const input = filtered.document.createElement('input');
    input.setAttribute('aria-label', 'Find chapter by number');
    input.value = '15';
    filtered.document.querySelector('.chapters__toolbar').appendChild(input);
    assert.match(filtered.run().message, /chapter number/);
});

test('oldest first never splices a saved tail into an ascending chapter list', () => {
    const saved = Array.from({length: 50}, (_, i) => series + '/chapter/x' + i);
    const f = library(50, saved, {busy: false, release: i => ({label: 'Ch. ' + (i + 1)})});
    const sort = f.document.createElement('button');
    sort.setAttribute('class', 'chapters__sort');
    sort.setAttribute('aria-label', 'Oldest first');
    f.document.querySelector('.chapters__toolbar').appendChild(sort);
    const result = f.run();
    assert.equal(result.resume, 0);
    assert.deepEqual(f.visited, [1, 2, 3]);
    assert.deepEqual(result.chapters.map(row => row.url), [...saved].reverse());
    const mixed = library(42, [], {busy: false});
    assert.equal(mixed.step().progress, 'chapters 2');
    mixed.document.querySelector('.chapters__toolbar').appendChild(sort.cloneNode(true));
    assert.match(mixed.run().message, /sort order changed/);
});

test('an unfinished partial first page cannot replace a known multi-page library', () => {
    const f = library(49, [], {busy: false, preferences: {savedCount: 48}});
    f.document.querySelector('nav').innerHTML = '';
    for (const node of [...f.list.children].slice(8)) node.remove();
    assert.equal(f.step().state, 'wait');
    assert.equal(f.step(900).state, 'wait');
    f.setPage(1);
    assert.equal(f.run().chapters.length, 49);
    const stalled = library(5, [], {busy: false, preferences: {savedCount: 100}});
    assert.match(stalled.run().message, /full saved chapter list/);
});


const img = i => 'https://o48.mfcdn1.xyz/mf/page-' + i + '.webp';
test('MangaFire recognizes a renamed image inside a numbered reader slot only', () => {
    const page = fixture('<div class="reader"><button class="reader-progress__segment" ' +
        'aria-label="Page 1 of 1"></button><img alt="Page 1" src="' + img('ad') + '">' +
        '<div class="reader-page"><img alt="Page 1" class="new-image" ' +
        'data-original-src="' + img(1) + '"></div></div>', {action: 'reader'});
    assert.deepEqual(page.run().pages, [img(1)]);
});
function lazyReader(length, radius = 4, bridge = source) {
    const f = fixture('<main class="reader"><div id="images"></div><div id="progress"></div></main>', { action: 'reader' }, bridge);
    function show(page, range = radius) {
        let html = '';
        for (let i = Math.min(length, page + range); i >= Math.max(1, page - range); i--) {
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
    return {...f, render: show};
}

checkReaderTiming('MangaFire', (length, start) => {
    const {document, step, render} = lazyReader(length, 2);
    const bar = document.querySelector('#progress');
    bar.children[start - 1].classList.add('reader-progress__segment--active');
    render(start);
    return {bar, render, step, expected: Array.from({length}, (_, i) => img(i + 1))};
});

for (const length of [1, 20, 97, 150]) {
    test('lazy reader returns every one of ' + length + ' pages in numeric order', () => {
        const result = lazyReader(length).run(45);
        assert.deepEqual(result.pages, Array.from({ length }, (_, i) => img(i + 1)));
    });
}

test('a reader mounting one image at a time does not jump past missing pages', () => {
    const f = lazyReader(24, 0);
    // Give a newly opened reader one poll to mount its neighbors.
    const pages = f.run(25).pages;
    assert.deepEqual(pages, Array.from({ length: 24 }, (_, i) => img(i + 1)));
});

test('MangaFire restores the starting page with reversed progress controls', () => {
    const f = lazyReader(41, 2);
    const bar = f.document.querySelector('#progress');
    const controls = Array.from(bar.children);
    const moves = [];
    controls[10].classList.add('reader-progress__segment--active');
    controls[10].click();
    controls.forEach((element, index) => element.addEventListener('click', () => moves.push(index + 1)));
    bar.replaceChildren(...controls.reverse());
    assert.deepEqual(f.run(80).pages, Array.from({ length: 41 }, (_, i) => img(i + 1)));
    assert.equal(moves.at(-1), 11);
});

test('MangaFire uses the mounted window when resuming far from page one, even with aria labels only', () => {
    for (const dataLabels of [true, false]) {
        const f = lazyReader(299, 3);
        const bar = f.document.querySelector('#progress');
        const controls = Array.from(bar.children);
        const moves = [];
        controls[178].classList.add('reader-progress__segment--active');
        controls[178].click();
        controls.forEach((element, index) => {
            if (!dataLabels) element.removeAttribute('data-label');
            element.addEventListener('click', () => moves.push(index + 1));
        });
        bar.replaceChildren(...controls.reverse());
        assert.deepEqual(f.run(45).pages, Array.from({ length: 299 }, (_, i) => img(i + 1)));
        assert.equal(moves.at(-1), 179);
        assert.ok(moves.length <= Math.ceil(299 / 7) + 2);
    }
});

test('MangaFire revisits a gap and uses smaller jumps if the mounted window shrinks', () => {
    const f = lazyReader(34, 3);
    const moves = [];
    for (const element of f.document.querySelectorAll('.reader-progress__segment')) {
        const target = Number(element.getAttribute('data-label'));
        element.addEventListener('click', () => {
            moves.push(target);
            for (const picture of f.document.querySelectorAll('.reader-page__image')) {
                if (picture.getAttribute('alt') !== 'Page ' + target) picture.remove();
            }
        });
    }
    assert.deepEqual(f.run(36).pages, Array.from({length: 34}, (_, i) => img(i + 1)));
    assert.deepEqual(moves.slice(0, 2), [8, 5]);
    assert.equal(moves.at(-1), 1);
});

test('MangaFire waits for real image URLs, a stable strip and a complete advertised count', () => {
    const f = lazyReader(3);
    const second = f.document.querySelector('[alt="Page 2"]');
    second.setAttribute('src', 'https://mfcdn.nl/loading.gif');
    second.setAttribute('data-src', img(2));
    assert.deepEqual(f.run().pages, [img(1), img(2), img(3)]);
    const strip = fixture('<main class="reader"><div class="reader-page">' +
        '<img class="reader-page__image" alt="Page 1" src="' + img(1) + '"></div>' +
        '<div class="reader-ending"></div></main>', { action: 'reader' });
    assert.equal(strip.step().state, 'wait');
    const image = strip.document.querySelector('.reader-page').cloneNode(true);
    image.firstElementChild.setAttribute('alt', 'Page 2');
    image.firstElementChild.setAttribute('src', img(2));
    strip.document.querySelector('.reader-ending').before(image);
    assert.equal(strip.step().state, 'wait');
    assert.deepEqual(strip.step(500).pages, [img(1), img(2)]);
    const changed = lazyReader(10, 1);
    assert.equal(changed.step().state, 'wait');
    changed.document.querySelector('[data-label="1"]').setAttribute('aria-label', 'Page 1 of 3');
    assert.match(changed.step().message, /count changed/i);
});

test('MangaFire reads the largest advertised page when only a preview is in src', () => {
    const f = lazyReader(3);
    const middle = f.document.querySelector('[alt="Page 2"]');
    middle.setAttribute('src', img('tiny'));
    middle.setAttribute('srcset', img('tiny') + ' 1x, ' + img(2) + ' 2x');
    assert.deepEqual(f.run().pages, [img(1), img(2), img(3)]);
});

test('MangaFire waits when a short count conflicts with mounted controls or pages', () => {
    for (const radius of [0, 3]) {
        const f = lazyReader(3, radius);
        const first = f.document.querySelector('[data-label="1"]');
        if (radius) while (first.nextElementSibling) first.nextElementSibling.remove();
        first.setAttribute('aria-label', 'Page 1 of 1');
        assert.equal(f.step().state, 'wait');
        first.setAttribute('aria-label', 'Page 1 of 3');
        assert.deepEqual(f.run().pages, [img(1), img(2), img(3)]);
    }
});

test('MangaFire prefers the updated page src to a stale currentSrc on a recycled image', () => {
    const f = lazyReader(3);
    const middle = f.document.querySelector('[alt="Page 2"]');
    Object.defineProperty(middle, 'currentSrc', {value: img(1)});
    assert.deepEqual(f.run().pages, [img(1), img(2), img(3)]);
});

test('MangaFire page requests tolerate renamed slugs and reject a redirect to another chapter', () => {
    const requested = series + '/chapter/one';
    const html = '<main class="reader"><button class="reader-progress__segment" data-label="1" ' +
        'aria-label="Page 1 of 1"></button><img class="reader-page__image" alt="Page 1" src="' + img(1) + '"></main>';
    for (const [actual, allowed] of [['/title/abc-renamed/chapter/one/', true],
        [series + '/chapter/two', false], ['/title/different/chapter/one', false]]) {
        const f = fixture(html, { action: 'reader', path: requested });
        f.location.pathname = actual;
        const result = f.run();
        if (allowed) assert.deepEqual(result.pages, [img(1)]);
        else assert.match(result.message, /chapter/i);
    }
});

// Virtual clock, not a network or iPhone benchmark. The first page is ready
// at time zero. Each following chapter list page takes 150 ms to render.
// Adjacent reader images mount immediately. Model the old host's fixed delay
// and the new host's requested retry interval, with the same DOM in both.
function measure(bridge, count) {
    const f = count ? library(count, [], { busy: false, bridge }) : lazyReader(97, 4, bridge);
    let ms = 0, delay = bridge.initialDelay, pending = null;
    for (let tries = 0; tries < 600; tries++) {
        ms += delay;
        if (pending && ms >= pending.readyAt) {
            f.list.innerHTML = pending.rows;
            f.list.setAttribute('aria-busy', 'false');
            pending = null;
        }
        const oldPage = f.visited?.length;
        const oldRows = f.list?.innerHTML;
        const result = f.step(delay);
        if (result.state === 'done') {
            if (count) assert.deepEqual(result.chapters.map(row => row.url),
                Array.from({ length: count }, (_, i) => series + '/chapter/x' + i));
            else assert.deepEqual(result.pages, Array.from({ length: 97 }, (_, i) => img(i + 1)));
            return ms;
        }
        assert.equal(result.state, 'wait');
        if (f.visited?.length !== oldPage) {
            pending = { readyAt: ms + 150, rows: f.list.innerHTML };
            f.list.innerHTML = oldRows;
            f.list.setAttribute('aria-busy', 'true');
        }
        delay = bridge === baseline ? (/^(chapters|page) /.test(result.progress) ? 205 : 320) : result.retryMs;
    }
    assert.fail('Simulated load stalled');
}

test('virtual waiting time improves on 1.6.8 with identical ordered results', t => {
    for (const count of [93, 353, 2455, 0]) {
        const oldMs = measure(baseline, count);
        const newMs = measure(source, count);
        t.diagnostic((count ? count + ' releases' : '97 images') + ': ' + oldMs + ' ms → ' + newMs + ' ms simulated');
        assert.ok(newMs < oldMs * 0.6);
    }
});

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
