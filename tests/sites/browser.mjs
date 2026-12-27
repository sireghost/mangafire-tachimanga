import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createContext, Script } from 'node:vm';
import { test } from 'node:test';
import { parseHTML } from '../../build/tests/worker.mjs';

export const read = path => readFileSync(path, 'utf8');
export const fixture = (site, name) => read('tests/sites/' + site + '/' + name + '.html');
const specs = JSON.parse(read('sources/catalog.json'));

// Execute the parser and the navigation checks actually sent by the signed JAR.
// Only isolated synthetic markup is used here. The test process does no HTTP.
export function makeBrowser(slug) {
    const site = specs[slug];
    const parser = read('build/tests/' + slug + '-parser.js');
    const scripts = JSON.parse(read('build/tests/' + slug + '-scripts.json'));
    const pageWindow = site.parser === 'Comix' ? read('web/PageWindow.js') + '\n' : '';
    assert.equal(parser, read('web/ResponsiveImages.js') + '\n' + read('web/ReaderCore.js') + '\n' +
        pageWindow + read('web/' + site.parser + '.js'));
    assert.ok(scripts.install.includes(parser));
    const engine = new Script(parser + '\ncreateWebReader(options)');
    const ready = new Script(scripts.ready);
    const install = new Script(scripts.install);
    const next = new Script(scripts.next);

    function open(action, html, path, extra = {}) {
        const { document } = parseHTML(html);
        const location = new URL(path, site.home);
        const options = {
            action, page: 1, fullCovers: true, chapters: true, path: location.pathname,
            series: site.series, origins: [site.home, ...site.mirrors], ...extra,
        };
        let now = 0;
        class Clock extends Date { static now() { return now; } }
        const scope = createContext({ URL, options, document, location, window: {}, Date: Clock });
        scope.window.location = location;
        scope.window.document = document;
        const read = engine.runInContext(scope);
        return {
            document, location, options, window: scope.window,
            advance(ms) { now += ms; },
            step() { return JSON.parse(JSON.stringify(read())); },
            ready() { return ready.runInContext(scope); },
            install() { return JSON.parse(install.runInContext(scope)); },
            next() { return JSON.parse(next.runInContext(scope)); },
        };
    }

    test(slug + ' checks navigation before installing and before every poll', () => {
        const page = open('catalog', '<html><body></body></html>', '/' + site.archive + '/');
        assert.equal(page.ready(), 'ready');
        assert.equal(page.next(), null);
        assert.equal(page.install().state, 'wait');
        assert.equal(page.next().state, 'wait');
        page.location.href = 'https://other.invalid/';
        assert.equal(page.ready(), null);
        assert.equal(page.install(), null);
        assert.equal(page.next(), null);
        assert.equal(page.step().state, 'error');
    });

    test(slug + ' distinguishes verification, HTTP errors and unexpected redirects from empty results', () => {
        const screen = open('catalog', '<html><head><title>Just a moment...</title></head><body></body></html>', '/');
        assert.equal(screen.step().state, 'wait');
        screen.advance(6800);
        assert.match(screen.step().message, /verification/);
        for (const title of ['403', '404 Not Found', '429 Please wait', '502', 'Access denied']) {
            const html = '<html><head><title>' + title + '</title></head><body></body></html>';
            assert.equal(open('catalog', html, '/').step().state, 'error');
        }
        const wrong = open('series', '<html><body></body></html>', '/' + site.series + '/a/');
        wrong.location.pathname = '/' + site.series + '/b/';
        assert.equal(wrong.step().state, 'error');
    });

    return open;
}
