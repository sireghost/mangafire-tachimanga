// The mobile and desktop readers can both be present in the same document.
// Keep offscreen pages available, excluding only explicitly hidden or ad markup.
const ignoredReader = 'noscript, [hidden], .ad, .ads';
function readerNode(selector, root = document) {
    const first = root.querySelector(selector);
    if (!first || !first.closest(ignoredReader)) return first;
    for (const node of root.querySelectorAll(selector)) if (!node.closest(ignoredReader)) return node;
    return null;
}

function readerNodes(selector, root) {
    const nodes = root.querySelectorAll(selector);
    if (!root.querySelector(ignoredReader)) return nodes;
    return Array.from(nodes).filter(node => !node.closest(ignoredReader));
}

// MangaFire and Comix mount only the current page and a few neighbors.
// Accumulate links by their real page number and restore the original position.
function makePageWindow(wait, done) {
    'use strict';
    const images = new Map();
    const seen = new Map();
    const pending = new Map();
    const loading = new Set();
    let turn = 0;
    let settling = false;
    let first = 1, missing = 1, goal = 0, target = 0;
    let ahead = null, measuredAgain = false, observeUntil = 0;
    const retryDelays = [500, 3000, 5000];
    let attempts = 0, sent = 0, latency = 50;

    function needsImage(number, image) {
        if (images.has(number)) return false;
        // A busy slot may already contain a valid-looking preview URL.
        if (!image.closest('[aria-busy="true"]')) return true;
        loading.add(number);
        return false;
    }

    function record(number, url) {
        // A reader may relabel an image, or replace its entire slot with
        // a copy of the previous image. Keep the wait tied to the page
        // number so replacing the node again cannot restart the timer.
        // A neighbor that was already collected can carry the old src
        // through several turns. A single previous window is not enough.
        if (seen.has(url) && seen.get(url) !== turn) {
            if (!pending.has(number)) pending.set(number, Date.now() + 5000);
            if (Date.now() < pending.get(number)) {
                settling = true;
                return;
            }
        }
        pending.delete(number);
        seen.set(url, turn);
        images.set(number, url);
    }

    function advance(total, activePage, move) {
        const relabeled = settling;
        settling = false;
        if (!target) {
            const current = activePage();
            if (Number.isInteger(current) && current > 0 && current <= total) first = current;
        }
        while (missing <= total && images.has(missing)) missing++;
        const busy = loading.has(missing);
        loading.clear();
        if (missing > total) {
            if (target) move(first);
            return done({pages: Array.from({length: total}, (_, i) => images.get(i + 1))});
        }

        // A center image can arrive before its neighbors. Allow up to two
        // short polls before switching to single-page steps.
        const now = Date.now();
        const progress = 'page ' + missing + ' of ' + total;
        // A click now could restart a slow request even if the progress bar
        // still shows the old page. The next poll will inspect the node again.
        if (relabeled) return wait(progress, 100);
        const center = target || first;
        const initial = !target && images.size <= 1;
        const gap = target > missing && goal === missing && images.has(target);
        // Give a busy page time to finish, then allow navigation in case
        // this page only loads when selected. Ignore unrelated busy slots.
        if (initial || gap || busy) {
            if (!observeUntil) observeUntil = now + (busy ? 1000 : 150);
            if (now < observeUntil) return wait(progress, 80);
        }
        if (ahead === null && images.has(center)) {
            // Measure the left side when resuming in the middle of a chapter.
            ahead = 0;
            while (ahead < 6) {
                const offset = ahead + 1;
                if (!images.has(center > offset ? center - offset : center + offset)) break;
                ahead++;
            }
        }
        if (goal !== missing) {
            if (attempts && images.has(target)) {
                latency = Math.max(latency * 0.75, now - sent);
                // A cold reader may initially provide just one image.
                if (ahead === 0 && !measuredAgain && missing > target + 1) {
                    ahead = Math.min(6, missing - target - 1);
                    measuredAgain = true;
                }
            }
            goal = missing;
            attempts = 0;
        } else if (gap) {
            ahead = 0;
            measuredAgain = true;
            attempts = 0;
        }

        // A repeated click can restart a slow page. Retry missed navigation
        // at most three times, then leave the site's pending render undisturbed.
        if (attempts) {
            const elapsed = now - sent;
            const retry = retryDelays[attempts - 1];
            if (!retry || elapsed < Math.max(retry, 2 * latency) ||
                (elapsed < 3500 && activePage() === target)) {
                return wait(progress, elapsed < 210 ? 55 : elapsed < 700 ? 90 : 175);
            }
        }
        let next = attempts ? missing : Math.min(missing + (ahead || 0), total);
        while (next > missing && images.has(next)) next--;
        // A disabled or unmounted button did not send a request.
        if (move(next) === false) return wait(progress);
        // Compare only across turns. Identical images arriving together
        // can both be collected immediately.
        turn++;
        target = next;
        observeUntil = 0;
        sent = now;
        attempts++;
        return wait(progress, Math.max(35, Math.min(180, Math.round(latency * 0.75))));
    }
    return {needsImage, record, advance};
}
