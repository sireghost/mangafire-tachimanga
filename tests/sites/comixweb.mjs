import assert from 'node:assert/strict';
import { test } from 'node:test';
import { fixture, makeBrowser } from './browser.mjs';
import { checkReaderTiming } from './reader-window.mjs';

const open = makeBrowser('comixweb');
const series = '/title/bb1-ocean';
const reader = series + '/1004-chapter-7';
const html = name => fixture('comix', name);
const numbers = n => Array.from({length: n}, (_, i) => i + 1);

test('Comix skips AVIF placeholders without dropping the actual poster', () => {
    const view = open('series', html('series'), series);
    view.document.querySelector('.mpage__poster img').setAttribute('data-original', '/images/covers/loading.avif');
    assert.equal(view.step().info.cover, 'https://comix.li/images/covers/bb/11/ocean.jpg');
});

test('Comix keeps the series title and validated cover if poster classes change', () => {
    const page = html('series').replace('mpage__title', 'new-title').replace('mpage__poster', 'new-poster');
    const view = open('series', page, series);
    view.document.head.innerHTML += '<meta property="og:image" content="/images/covers/bb/11/ocean@280.jpg">';
    assert.equal(view.step().info.cover, 'https://comix.li/images/covers/bb/11/ocean.jpg');
    const unrelated = open('series', page.replace('class="mpage"', 'class="other"'), series);
    assert.equal(unrelated.step().state, 'wait');
});

test('Comix tries validated lazy alternatives inside numbered slots when reader markup changes', () => {
    const page = open('reader', html('reader'), reader);
    const node = page.document.querySelector('img.rpage-page__img');
    node.className = 'new-image';
    node.setAttribute('data-src', 'https://bad.invalid/hi/unrelated');
    node.setAttribute('data-lazy-srcset', 'https://abc.example.site/hi/small 1x, ' +
        'https://abc.example.site/hi/full 2x, https://other.invalid/unrelated 3x');
    assert.equal(page.step().pages[0], 'https://abc.example.site/hi/full');
});

test('Comix rejects unsupported image hosts without waiting for a navigation timeout', () => {
    const view = open('reader', html('reader').replace('abc.example.site', 'cdn.invalid'), reader);
    const result = view.step();
    assert.equal(result.state, 'error');
    assert.match(result.message, /page 1/);
});

test('Comix accepts lazy 1x images without mistaking internal commas for separators', () => {
    const url = 'https://abc.example.site/hi/page?crop=0,30';
    const page = open('reader', html('reader'), reader);
    page.document.querySelector('img.rpage-page__img').setAttribute('data-srcset',
        'data:image/gif;base64,blank, ' + url + ', https://other.invalid/bad 4x');
    assert.equal(page.step().pages[0], url);
});

test('a changed primary link and count format preserve Comix groups and reject a partial page', () => {
    const changed = html('series').replaceAll('mchap-row__primary', 'new-link').replace('1 to 4 of 4', '1–4 / 4');
    const result = open('series', changed, series).step();
    assert.equal(result.chapters.length, 4);
    assert.equal(result.chapters[1].scanlator, 'Example Press');
    assert.equal(result.chapters[1].official, true);
    assert.equal(open('series', changed.replace('1–4 / 4', '1–4 / 9'), series).step().state, 'wait');
});

test('Comix honors picture sources, explicit originals and smaller covers', () => {
    const low = '/images/covers/aa/low.jpg';
    const high = '/images/covers/aa/high.jpg';
    const markup = '<picture><source media="print" srcset="/images/covers/aa/print.jpg 4x">' +
        '<source type="image/webp" srcset="' + low + ' 1x, ' + high + ' 3x, https://other.invalid/bad.jpg 4x">' +
        '<img src="' + low + '"></picture>';
    for (const fullCovers of [true, false]) {
        const view = open('series', html('series'), series, {fullCovers});
        view.document.querySelector('.mpage__poster').innerHTML = markup;
        assert.equal(view.step().info.cover, 'https://comix.li' + (fullCovers ? high : low));
    }
    const page = open('reader', html('reader'), reader);
    const image = page.document.querySelector('img.rpage-page__img');
    image.setAttribute('srcset', 'https://abc.example.site/hi/one 1x, https://abc.example.site/hi/original 2x');
    assert.equal(page.step().pages[0], 'https://abc.example.site/hi/original');
});

test('list catalog, full cover URLs, first, last and numeric-only navigation', () => {
    const list = open('catalog', html('archive'), '/browse');
    const page = list.step();
    assert.equal(page.state, 'done');
    assert.equal(page.next, true);
    assert.deepEqual(page.items.map(row => row.title), ['Grey Ocean', 'Ocean']);
    assert.equal(page.items[1].cover, 'https://comix.li/images/covers/bb/11/ocean.jpg');
    assert.equal(open('catalog', html('archive'), '/browse', {fullCovers: false}).step()
        .items[0].cover, 'https://comix.li/images/covers/cc/2f/sea@280.jpg');
    const grid = open('catalog', html('grid'), 'https://comix.st/browse?page=2', {page: 2});
    const last = grid.step();
    assert.equal(last.next, false);
    assert.deepEqual(last.items.map(row => row.title), ['Paper Boat', 'Storm']);
    assert.equal(last.items[0].cover, 'https://comix.st/images/covers/dd/31/river.jpg');
    assert.equal(last.items[1].cover, 'https://comix.st/images/covers/ee/42/grey.jpg');
    const nav = grid.document.querySelector('.npager');
    nav.innerHTML += '<button class="npager__nav" aria-label="Next page"></button>';
    assert.equal(grid.step().next, true);
    nav.querySelector('.npager__nav').setAttribute('aria-disabled', 'true');
    assert.equal(grid.step().next, false);
});

test('duplicate Comix cards prefer an explicit full cover and honor the data-saving setting', () => {
    for (const fullCovers of [true, false]) {
        const page = open('catalog', html('archive'), '/browse', { fullCovers });
        const card = page.document.querySelector('[href="/title/bb1-ocean"]').closest('article');
        const duplicate = card.cloneNode(true);
        duplicate.querySelector('img').setAttribute('src', '/images/covers/bb/11/updated.jpg');
        card.after(duplicate);
        for (const reverse of [false, true]) {
            if (reverse) card.before(duplicate);
            const result = page.step();
            assert.equal(result.items.length, 2);
            assert.equal(result.items[1].cover, 'https://comix.li/images/covers/bb/11/' +
                (fullCovers ? 'updated.jpg' : 'ocean@280.jpg'));
        }
    }
});

test('wrong page, incomplete load, site errors and genuine empty results', () => {
    const list = open('catalog', html('archive'), '/browse?page=2', {page: 2});
    assert.equal(list.step().state, 'wait');
    const root = list.document.querySelector('.list-wrap');
    root.innerHTML = '<div class="list-empty">No comics match your filters.</div>';
    root.setAttribute('aria-busy', 'true');
    assert.equal(list.step().state, 'wait');
    root.removeAttribute('aria-busy');
    assert.deepEqual(list.step(), {state: 'done', items: [], next: false});
    root.innerHTML = '<div role="alert">Connection lost</div>';
    assert.equal(list.step().message, 'Connection lost');
    root.innerHTML = '';
    assert.equal(list.step().state, 'wait');
});

test('metadata, alternate names, combined credits, useful labels and no uploader attribution', () => {
    const page = open('series', html('series'), series, {showAliases: true}).step();
    assert.equal(page.info.url, series);
    assert.equal(page.info.cover, 'https://comix.li/images/covers/bb/11/ocean.jpg');
    assert.equal(page.info.description, 'Two sailors find a hidden island.\n\nAlternative titles\n바다\nThe Sea');
    assert.equal(page.info.author, 'Writer A, Writer B');
    assert.equal(page.info.artist, 'Artist C');
    assert.equal(page.info.genres, 'Adventure, Fantasy, Full Color');
    assert.equal(page.total, 4);
    assert.deepEqual(page.chapters.map(row => row.scanlator), ['Harbor Scans', 'Example Press', '', '']);
    assert.deepEqual(page.chapters.map(row => row.official), [false, true, false, false]);
    assert.deepEqual(page.chapters.map(row => row.number), ['Ch.7', 'Ch.7', 'Ch.6.5', 'Vol.1']);
    assert.equal(page.chapters[3].name, '');
    const credits = html('series').replace('>Story<', '>Story &amp; Art<').split('<section')[0] + '</div></body></html>';
    const metadata = open('series', credits, series, {chapters: false}).step();
    assert.equal(metadata.info.artist, 'Writer A, Writer B, Artist C');
    assert.equal(metadata.info.description, 'Two sailors find a hidden island.');
    assert.equal(metadata.chapters, undefined);
});

test('a finished series can still have outstanding chapters on Comix', () => {
    const finished = html('series').replace('Releasing', 'Finished');
    const badge = '<span class="mpage__badge mpage__badge--incomplete">Incomplete · 410 / 412</span>';
    const content = finished.replace('Finished</span>', 'Finished</span>' + badge);
    const partial = open('series', content, series).step();
    assert.equal(partial.info.incomplete, true);
    assert.ok(partial.info.description.endsWith('Available on Comix: 410 of 412 chapters.'));
    assert.equal(partial.chapters.length, 4, 'publication count and release count are separate');
    assert.equal(open('series', finished, series).step().info.incomplete, false);
});

test('the temporary group selection restores the site choice even across delayed renders', () => {
    for (const mode of ['ready', 'broken', 'late menu', 'late rows', 'disabled on restore']) {
        const page = open('series', html('series'), series);
        const menu = page.document.querySelector('.mpage__group');
        const trigger = menu.querySelector('button');
        trigger.setAttribute('aria-expanded', 'false');
        trigger.textContent = 'Harbor Scans';
        const choices = [];
        let waiting;
        trigger.addEventListener('click', () => {
            trigger.setAttribute('aria-expanded', 'true');
            for (const label of ['All groups', 'Harbor Scans']) {
                const item = page.document.createElement('button');
                item.setAttribute('role', 'menuitemradio');
                item.textContent = label;
                item.addEventListener('click', () => {
                    choices.push(label);
                    trigger.textContent = label;
                    trigger.setAttribute('aria-expanded', 'false');
                    for (const other of menu.querySelectorAll('[role=menuitemradio]')) other.remove();
                });
                if (mode === 'late menu' && !choices.length && label === 'All groups') waiting = item;
                else menu.appendChild(item);
            }
        });
        if (mode === 'broken') page.document.querySelector('.mchap-row__primary').setAttribute('href', '/title/other/321');
        const list = page.document.querySelector('.mchap-list');
        const saved = list.innerHTML;
        const hint = page.document.querySelector('.mchap-foot__hint');
        if (mode === 'late rows') {
            list.replaceChildren(list.firstElementChild);
            hint.textContent = 'Showing 1 to 1 of 1 items';
        }
        let result;
        for (let i = 0; i < 30; i++) {
            if (i === 4 && waiting) menu.appendChild(waiting);
            if (mode === 'late rows' && i === 7) {
                list.innerHTML = saved;
                hint.textContent = 'Showing 1 to 4 of 4 items';
            }
            if (mode === 'disabled on restore') {
                if (i === 2) trigger.setAttribute('disabled', '');
                if (i === 13) trigger.removeAttribute('disabled');
            }
            result = page.step();
            if (result.state !== 'wait') break;
            page.advance(100);
        }
        if (mode === 'broken') assert.match(result.message, /link/);
        else assert.equal(result.chapters?.length, 4, mode);
        assert.deepEqual(choices, ['All groups', 'Harbor Scans'], mode);
        assert.equal(trigger.textContent, 'Harbor Scans');
    }
});

test('an active search cannot shrink the saved list and ascending order uses a full scan', () => {
    const search = '<label class="mchap-search"><input value="7"></label>';
    const filtered = open('series', html('series').replace('<ul', search + '<ul'), series);
    assert.match(filtered.step().message, /search/);
    const previous = numbers(60).reverse().map(chapterPath);
    const page = open('series', html('series'), series, {previous, previousCount: 60});
    const section = page.document.querySelector('.mpage__chapters');
    const toolbar = '<div class="mchap-toolbar__sort"><button aria-pressed="true" title="Sort by chapter (asc)"></button></div>';
    section.innerHTML = toolbar + sectionPage(60, 1);
    assert.equal(page.step().state, 'wait');
    section.innerHTML = toolbar + sectionPage(60, 2);
    assert.equal(page.step().state, 'wait');
    section.innerHTML = toolbar + sectionPage(60, 3);
    const full = page.step();
    assert.equal(full.resume, 0);
    assert.deepEqual(full.chapters.map(row => row.url), [...previous].reverse());
    const mixed = open('series', html('series'), series);
    const container = mixed.document.querySelector('.mpage__chapters');
    container.innerHTML = sectionPage(30, 1);
    mixed.step();
    container.innerHTML = toolbar + sectionPage(30, 2);
    assert.match(mixed.step().message, /sort order changed/);
});

test('chapter group filters, changed links, duplicates, partial results and no chapters', () => {
    const marked = (from, to) => open('series', html('series').replace(from, to), series).step();
    assert.match(marked('All groups', 'Harbor Scans').message, /All groups/);
    assert.match(marked('/title/bb1-ocean/1004', '/title/other/1004').message, /link/);
    assert.match(marked('1003-chapter-7', '1004-chapter-7').message, /moved/);
    assert.equal(marked('1 to 4 of 4', '1 to 5 of 5').state, 'wait');
    assert.equal(marked('1 to 4 of 4', '1 to 4 of 12').state, 'wait');
    const title = open('series', html('series'), series);
    const section = title.document.querySelector('.mpage__chapters');
    section.innerHTML = '<div class="mchap-empty">No chapters yet.</div>';
    assert.deepEqual(title.step().chapters, []);
    section.innerHTML = '<div class="mchap-error">Failed to fetch chapters.</div>';
    assert.match(title.step().message, /Failed/);
});

const chapterPath = num => series + '/' + (10000 + num) + '-chapter-' + num;
function sectionPage(total, page, navArrow = false) {
    const start = (page - 1) * 20;
    const end = Math.min(start + 20, total);
    const rows = numbers(end - start).map(i => {
        const num = total - start - i + 1;
        return '<li class="mchap-item"><div class="mchap-row"><a class="mchap-row__primary" href="' +
            chapterPath(num) + '"><span class="mchap-row__ch">Ch.' + num + '</span></a>' +
            '<span class="mchap-row__time">5d ago</span></div></li>';
    });
    const next = navArrow ? '<button class="npager__nav" aria-label="Next page"></button>' :
        '<button class="npager__num">' + (page + 1) + '</button>';
    return '<ul class="mchap-list">' + rows.join('') + '</ul>' +
        '<div class="mchap-foot"><span class="mchap-foot__hint">Showing ' + (start + 1) + ' to ' + end +
        ' of ' + total.toLocaleString('en-US') + ' items</span></div>' +
        '<nav class="npager"><button class="npager__num is-active" aria-current="page">' + page + '</button>' +
        (end < total ? next : '') + '</nav>';
}

for (const total of [38, 302, 2349]) {
    test('all ' + total + ' releases across ' + Math.ceil(total / 20) + ' pages, in order', () => {
        const view = open('series', html('series'), series);
        const section = view.document.querySelector('.mpage__chapters');
        let clicks = 0;
        section.addEventListener('click', () => { clicks++; });
        const pages = Math.ceil(total / 20);
        for (const n of numbers(pages)) {
            section.innerHTML = sectionPage(total, n, total > 100);
            const result = view.step();
            if (n < pages) {
                assert.equal(result.progress, 'chapter page ' + (n + 1));
                assert.equal(clicks, n);
                assert.equal(view.step().state, 'wait');
                assert.equal(clicks, n);
            } else {
                assert.equal(result.total, total);
                assert.equal(result.state, 'done');
                assert.deepEqual(result.chapters.map(ch => ch.url), numbers(total).reverse().map(chapterPath));
            }
        }
        assert.equal(clicks, pages - 1);
    });
}

test('separate renders for navigation and chapter rows do not replay stale results', () => {
    const view = open('series', html('series'), series);
    const section = view.document.querySelector('.mpage__chapters');
    section.innerHTML = sectionPage(38, 1);
    assert.equal(view.step().progress, 'chapter page 2');
    section.querySelector('.npager__num.is-active').textContent = '2';
    assert.equal(view.step().state, 'wait');
    section.innerHTML = sectionPage(38, 2);
    section.setAttribute('aria-busy', 'true');
    assert.equal(view.step().state, 'wait');
    section.removeAttribute('aria-busy');
    assert.equal(view.step().chapters.length, 38);
});

test('changed release count and duplicate rows across page boundaries stop the refresh', () => {
    for (const failure of ['count', 'duplicate']) {
        const view = open('series', html('series'), series);
        const section = view.document.querySelector('.mpage__chapters');
        section.innerHTML = sectionPage(38, 1);
        assert.equal(view.step().state, 'wait');
        section.innerHTML = failure === 'count' ? sectionPage(39, 2) :
            sectionPage(38, 2).replace(chapterPath(12), chapterPath(31));
        assert.match(view.step().message, failure === 'count' ? /count changed/ : /moved/);
    }
});

test('history reuse requires an exact ordered page and matching remaining size', () => {
    const previous = numbers(60).reverse().map(chapterPath);
    const scan = (links, count) => {
        const view = open('series', html('series'), series, {previous: links, previousCount: count});
        const section = view.document.querySelector('.mpage__chapters');
        section.innerHTML = sectionPage(61, 1);
        assert.equal(view.step().state, 'wait');
        section.innerHTML = sectionPage(61, 2);
        return view.step();
    };
    const reused = scan(previous, 60);
    assert.equal(reused.chapters.length, 40);
    assert.equal(reused.resume, 39);
    assert.equal(reused.total, 61);
    assert.equal(scan(previous, 59).state, 'wait');
    const changed = previous.slice();
    changed[35] = chapterPath(12345);
    assert.equal(scan(changed, 60).state, 'wait');
});

function readerWindow(count, mode, start, skip = 0, radius = 2) {
    const view = open('reader', html('reader'), reader);
    const main = view.document.querySelector('.rpage-main');
    const bar = view.document.querySelector('.rpage-progress');
    main.className = 'rpage-main rpage-main--' + mode;
    const url = i => 'https://abc.example.site/hi/' + i;
    const order = numbers(count);
    const moves = [];
    function render(active, range = radius) {
        main.innerHTML = order.map(i => {
            const mounted = Math.abs(i - active) <= range;
            if (!mounted && mode !== 'long-strip') return '';
            const img = mounted && i !== skip ?
                '<img class="rpage-page__img" alt="Page ' + i + '" src="' + url(i) + '">' :
                '<div class="rpage-page__loader"></div>';
            return '<div class="rpage-page" data-page="' + i + '">' + img + '</div>';
        }).join('');
    }
    bar.innerHTML = order.map(i => '<button class="rpage-progress__seg' + (i === start ? ' is-active' : '') +
        '" aria-label="Go to page ' + i + '"></button>').join('');
    Array.from(bar.children).forEach((el, i) => el.addEventListener('click', () => {
        moves.push(i + 1);
        render(i + 1);
    }));
    render(start);
    return {view, main, bar, moves, expected: order.map(url), render};
}

checkReaderTiming('Comix', (count, start) => {
    const {view, bar, render, expected} = readerWindow(count, 'single', start);
    return {bar, render, expected, step(ms) { view.advance(ms); return view.step(); }};
});

test('a virtual long strip can mount just the numbered slots around the current page', () => {
    const {view, main, bar, moves, expected} = readerWindow(63, 'single', 37);
    main.className = 'rpage-main rpage-main--long-strip';
    bar.replaceChildren(...Array.from(bar.children).reverse());
    for (let i = 0; i < 24; i++) {
        assert.ok(main.children.length <= 5);
        const result = view.step();
        if (result.state === 'done') {
            assert.deepEqual(result.pages, expected);
            assert.equal(moves.at(-1), 37);
            return;
        }
        view.advance(result.retryMs);
    }
    assert.fail('A moving strip did not finish');
});

test('a partial progress bar or a duplicate page number cannot truncate a strip', () => {
    for (const issue of ['extra holder', 'duplicate', 'missing holder', 'missing button']) {
        const {view, main, bar, moves} = readerWindow(5, 'long-strip', 3, issue === 'missing holder' ? 3 : 0);
        if (issue === 'extra holder') main.appendChild(main.firstElementChild.cloneNode(true));
        if (issue === 'duplicate') bar.children[1].setAttribute('aria-label', 'Go to page 3');
        if (issue === 'missing holder') main.children[2].remove();
        if (issue === 'missing button') bar.lastElementChild.remove();
        for (let i = 0; i < 12; i++) {
            assert.equal(view.step().state, 'wait', issue);
            view.advance(400);
        }
        assert.ok(moves.length <= 4);
    }
});

test('a late progress bar can grow to match numbered images without a premature result', () => {
    const {view, bar, expected} = readerWindow(5, 'single', 3);
    const last = bar.lastElementChild;
    last.remove();
    assert.equal(view.step().state, 'wait');
    bar.appendChild(last);
    assert.deepEqual(view.step().pages, expected);
});

test('a virtual strip near the end waits for its real progress bar', () => {
    const {view, main, bar, expected} = readerWindow(11, 'single', 10);
    main.classList.add('rpage-main--long-strip');
    const controls = Array.from(bar.children);
    bar.replaceChildren();
    assert.equal(view.step().state, 'wait');
    view.advance(550);
    assert.equal(view.step().state, 'wait');
    bar.append(...controls);
    for (let i = 0; i < 10; i++) {
        const result = view.step();
        if (result.state === 'done') return assert.deepEqual(result.pages, expected);
        assert.equal(result.state, 'wait');
        view.advance(250);
    }
    assert.fail('A late progress bar did not recover');
});

for (const [mode, count, start, radius] of [
    ['single', 34, 5, 2], ['long-strip', 40, 1, 2], ['long-strip', 143, 83, 2],
    ['long-strip', 202, 1, 2], ['single', 21, 17, 0],
    ['long-strip', 299, 179, 3], ['single', 97, 1, 5], ['single', 100, 92, 1],
]) {
    test(mode + ' reader collects all ' + count + ' pages from a moving window, radius ' + radius, () => {
        const {view, moves, expected} = readerWindow(count, mode, start, 0, radius);
        let result;
        for (let i = 0; i < count * 2 + 5; i++) {
            result = view.step();
            if (result.state !== 'wait') break;
            view.advance(result.retryMs);
        }
        assert.equal(result.state, 'done');
        assert.deepEqual(result.pages, expected);
        assert.equal(moves.at(-1), start);
        assert.ok(moves.length <= Math.ceil(count / (2 * radius + 1)) + 2);
    });
}

test('a slow image does not cause a click on every poll and a delayed response still completes', () => {
    const {view, main, moves, expected} = readerWindow(12, 'long-strip', 1, 4);
    for (let i = 0; i < 80; i++) {
        assert.equal(view.step().state, 'wait');
        view.advance(50);
    }
    assert.ok(moves.length <= 6);
    assert.equal(moves.at(-1), 4);
    main.querySelector('[data-page="4"]').innerHTML =
        '<img class="rpage-page__img" alt="Page 4" src="' + expected[3] + '">';
    for (let i = 0; i < 12; i++) {
        const result = view.step();
        if (result.state === 'done') {
            assert.deepEqual(result.pages, expected);
            assert.equal(moves.at(-1), 1);
            return;
        }
        view.advance(result.retryMs);
    }
    assert.fail('The reader did not resume after the image arrived');
});

test('unmounted slots, an unrelated preview and shuffled controls keep numeric page identity', () => {
    const {view, main, bar, expected, moves} = readerWindow(23, 'single', 7, 0, 3);
    const buttons = Array.from(bar.children);
    bar.replaceChildren(...buttons.slice(12), ...buttons.slice(0, 12));
    for (let i = 0; i < 12; i++) {
        const preview = view.document.createElement('img');
        preview.className = 'rpage-page__img';
        preview.setAttribute('alt', 'Page 1');
        preview.setAttribute('src', 'https://abc.example.site/hi/preview');
        main.prepend(preview);
        const result = view.step();
        if (result.state === 'done') {
            assert.deepEqual(result.pages, expected);
            assert.equal(moves.at(-1), 7);
            return;
        }
        view.advance(result.retryMs);
    }
    assert.fail('Shuffled controls stalled');
});

test('revisit a missing image, wait for the real link and preserve reading order', () => {
    const {view, main, moves, expected} = readerWindow(8, 'long-strip', 1, 4);
    for (let i = 0; i < 10; i++) {
        const step = view.step();
        assert.equal(step.state, 'wait');
        view.advance(100);
    }
    assert.ok(moves.includes(4));
    const gap = () => main.querySelector('[data-page="4"]');
    gap().innerHTML = '<img class="rpage-page__img" alt="Page 5" src="' + expected[4] + '">';
    assert.equal(view.step().state, 'wait');
    gap().innerHTML = '<img class="rpage-page__img" alt="Page 4" src="' + expected[3] + '">';
    let label = view.step();
    for (let i = 0; i < 6 && label.state === 'wait'; i++) {
        view.advance(250);
        label = view.step();
    }
    assert.deepEqual(label.pages, expected);
});

test('reject a partial strip, ignore unrelated images, catch a reader failure', () => {
    const view = open('reader', html('reader'), reader);
    assert.deepEqual(view.step().pages, ['https://abc.example.site/hi/one',
        'https://def.example.site/hi/two', 'https://abc.example.site/hi/three']);
    const short = open('reader', html('reader'), reader);
    short.document.querySelector('[data-page="2"]').remove();
    assert.equal(short.step().state, 'wait');
    short.document.querySelector('.rpage').innerHTML = '<div class="rpage-error">Chapter unavailable</div>';
    assert.equal(short.step().message, 'Chapter unavailable');
});

test('a late progress bar, a control-free strip and a changing reader count', () => {
    const view = open('reader', html('reader'), reader);
    const bar = view.document.querySelector('.rpage-progress');
    const controls = bar.innerHTML;
    bar.innerHTML = '';
    assert.equal(view.step().state, 'wait');
    view.advance(200);
    assert.equal(view.step().state, 'wait');
    bar.innerHTML = controls;
    assert.equal(view.step().pages.length, 3);
    const plain = open('reader', html('reader'), reader);
    plain.document.querySelector('.rpage-progress').remove();
    assert.equal(plain.step().state, 'wait');
    plain.advance(400);
    assert.equal(plain.step().pages.length, 3);
    const sliding = readerWindow(8, 'single', 1);
    assert.equal(sliding.view.step().state, 'wait');
    sliding.bar.lastElementChild.remove();
    assert.match(sliding.view.step().message, /count changed/);
});

test('chapter lists without range labels must settle before returning a result', () => {
    const view = open('series', html('series'), series);
    view.document.querySelector('.mchap-foot').remove();
    assert.equal(view.step().state, 'wait');
    view.advance(60);
    assert.equal(view.step().state, 'wait');
    view.advance(50);
    assert.equal(view.step().chapters.length, 4);
});

test('a late chapter count cannot finish with just the first 20 rows or truncate a saved list', () => {
    for (const savedCount of [0, 38]) {
        const view = open('series', html('series'), series, {savedCount});
        const section = view.document.querySelector('.mpage__chapters');
        section.innerHTML = sectionPage(savedCount ? 4 : 20, 1).split('<div class="mchap-foot">')[0];
        assert.equal(view.step().state, 'wait');
        view.advance(1000);
        assert.equal(view.step().state, 'wait');
        section.innerHTML = sectionPage(38, 1);
        assert.equal(view.step().progress, 'chapter page 2');
        section.innerHTML = sectionPage(38, 2);
        assert.equal(view.step().chapters.length, 38);
    }
});

test('remove only redundant chapter labels, preserving different numbers, volume notes and prologues', () => {
    const result = text => open('series', html('series').replace('Arrivals', text), series).step().chapters[0].name;
    assert.equal(result('Chapter 7: Start'), 'Start');
    assert.equal(result('Ch.7 – Part 1'), 'Part 1');
    assert.equal(result('Chapter 7.5: Different'), 'Chapter 7.5: Different');
    assert.equal(result('Chapter 77'), 'Chapter 77');
    assert.equal(result('Volume 1'), 'Volume 1');
    const prologue = html('series').replace('Vol.1', 'Ch.0').replace('Volume 1', 'Prologue');
    const row = open('series', prologue, series).step().chapters.at(-1);
    assert.equal(row.number, 'Ch.0');
    assert.equal(row.name, 'Prologue');
});

test('switching domains keeps relative paths but rejects a different series mid-refresh', () => {
    const view = open('series', html('series'), series);
    const section = view.document.querySelector('.mpage__chapters');
    section.innerHTML = sectionPage(38, 1);
    assert.equal(view.step().state, 'wait');
    view.location.href = 'https://comix.ws' + series + '?page=2';
    section.innerHTML = sectionPage(38, 2);
    assert.equal(view.step().chapters.length, 38);
    view.location.href = 'https://comix.ws/title/different?page=2';
    assert.match(view.step().message, /another title/);
});

test('a renamed title or chapter still requires both stable Comix IDs', () => {
    const updated = '/title/bb1-ocean-renamed/1004-chapter-seven';
    const page = open('reader', html('reader'), updated, {path: reader});
    assert.equal(page.step().pages.length, 3);
    for (const address of [
        updated.replace('bb1-', 'bb2-'),
        updated.replace('/1004-', '/1005-'),
        updated.replace('/1004-', '/10040-'),
        updated + '/another',
        series,
    ]) {
        page.location.pathname = address;
        assert.match(page.step().message, /redirected/);
    }
    const newer = series + '-new';
    const title = open('series', html('series').replaceAll(series, newer), newer, {path: series});
    assert.equal(title.step().chapters.length, 4);
});

test('numbered reader slots retain their order even when the controls and images are reversed', () => {
    const {view, main, bar, expected} = readerWindow(34, 'single', 20);
    bar.replaceChildren(...Array.from(bar.children).reverse());
    let result;
    for (let n = 0; n < 36; n++) {
        main.replaceChildren(...Array.from(main.children).reverse());
        result = view.step();
        if (result.state !== 'wait') break;
        view.advance(100);
    }
    assert.deepEqual(result.pages, expected);
});

test('the first catalog result must be a local series, even if a banner shares the same card layout', () => {
    const view = open('catalog', html('archive'), '/browse');
    const grid = view.document.querySelector('.list-grid');
    const original = grid.firstElementChild;
    const copy = original.cloneNode(true);
    grid.prepend(copy);
    assert.equal(view.step().items.length, 2);
    copy.querySelector('.lrow__title-link').setAttribute('href', 'https://other.invalid/title/fake');
    original.querySelector('.lrow__title-link').setAttribute('href', reader);
    assert.deepEqual(view.step().items.map(i => i.url), [series]);
});
