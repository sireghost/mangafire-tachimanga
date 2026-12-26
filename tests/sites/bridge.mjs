import { createInterface } from 'node:readline';
import { createContext, Script } from 'node:vm';
import { parseHTML } from '../../build/tests/worker.mjs';

// This process runs the exact scripts passed to the desktop WebView mock.
// The only documents it can open are synthetic strings sent by the host tests.
const input = createInterface({ input: process.stdin, crlfDelay: Infinity });
const views = new Map();
const cache = new Map();
for await (const line of input) {
    try {
        const { id, dispose, url, html, script, mode } = JSON.parse(line);
        if (dispose !== undefined) {
            if (!views.delete(dispose)) throw new Error('Already closed view: ' + dispose);
            process.stdout.write(JSON.stringify({ remaining: views.size }) + '\n');
            continue;
        }
        let scope = views.get(id);
        if (typeof html === 'string') {
            const { document } = parseHTML(html);
            if (scope) {
                scope.document.head.replaceWith(document.head);
                scope.document.body.replaceWith(document.body);
            } else {
                const location = new URL(url);
                const window = { location, document };
                scope = createContext({ URL, document, location, window });
                views.set(id, scope);
            }
        }
        if (!scope || !script) throw new Error('Missing fixture or JavaScript');
        if (!cache.has(script)) {
            if (cache.size >= 24) cache.clear();
            cache.set(script, new Script(script));
        }
        const value = cache.get(script).runInContext(scope, { timeout: 3000 });
        const result = mode === 'raw' && typeof value === 'string' ? value : JSON.stringify(value ?? null);
        process.stdout.write(JSON.stringify({ result }) + '\n');
    } catch (error) {
        process.stdout.write(JSON.stringify({ error: error.message }) + '\n');
    }
}
