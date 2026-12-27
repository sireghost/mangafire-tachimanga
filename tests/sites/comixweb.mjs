import assert from 'node:assert/strict';
import { test } from 'node:test';
import { fixture, makeBrowser } from './browser.mjs';

const open = makeBrowser('comixweb');
const series = '/title/bb1-ocean';
const reader = series + '/1004-chapter-7';
const html = name => fixture('comix', name);
const numbers = n => Array.from({length: n}, (_, i) => i + 1);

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

test('catalog replaces a duplicate small Comix cover with the full image', () => {
    const duplicate = html('archive').replace(
        '    </div></div>\n    <nav',
        '        <article class="lrow"><a class="lrow__poster" href="/title/bb1-ocean">' +
        '<img src="/images/covers/bb/11/ocean.jpg"></a><a class="lrow__title-link" ' +
        'href="/title/bb1-ocean"><h3 class="lrow__title">Ocean</h3></a></article>\n' +
        '    </div></div>\n    <nav',
    );
    const result = open('catalog', duplicate, '/browse/').step();
    assert.equal(result.items.find(x => x.url === '/title/bb1-ocean').cover,
        'https://comix.li/images/covers/bb/11/ocean.jpg');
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
    function render(active) {
        main.innerHTML = order.map(i => {
            const mounted = Math.abs(i - active) <= radius;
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

for (const [mode, count, start, radius] of [
    ['single', 34, 5, 2], ['long-strip', 40, 1, 2], ['long-strip', 143, 83, 2],
    ['long-strip', 202, 1, 2], ['single', 21, 17, 0],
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
        assert.ok(moves.length <= (radius ? Math.ceil(count / 5) + 2 : count + 3));
    });
}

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
