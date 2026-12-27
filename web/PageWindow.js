// MangaFire and Comix mount only the current page and a few neighbors.
// Accumulate links by their real page number and restore the original position.
function makePageWindow(wait, done) {
    'use strict';
    const images = new Map();
    let first = 0, missing = 1, goal = 0, target = 0, ahead = null;
    let attempts = 0, retryAt = 0;
    function advance(total, activePage, move) {
        if (!first) {
            const current = activePage();
            first = Number.isInteger(current) && current > 0 && current <= total ? current : 1;
        }
        while (missing <= total && images.has(missing)) missing++;
        if (missing > total) {
            if (target) move(first);
            return done({pages: Array.from({length: total}, (_, i) => images.get(i + 1))});
        }
        // Measure the initial window around the active page, even if a saved
        // chapter opened in the middle. At the left edge use the right side.
        const center = target || first;
        if (ahead === null && images.has(center)) {
            ahead = 0;
            while (ahead < 6) {
                const offset = ahead + 1;
                if (!images.has(center > offset ? center - offset : center + offset)) break;
                ahead++;
            }
        }
        if (goal !== missing) {
            goal = missing;
            attempts = 0;
        } else if (target > missing && images.has(target)) {
            // The window shrank, or the site mounts only forward neighbors.
            // Go directly to the hole before collecting any more pages.
            ahead = 0;
            attempts = 0;
        }
        const now = Date.now();
        const progress = 'page ' + missing + ' of ' + total;
        if (attempts && now < retryAt) return wait(progress, attempts === 1 ? 65 : 125);
        target = attempts ? missing : Math.min(missing + (ahead || 0), total);
        while (target > missing && images.has(target)) target--;
        move(target);
        // Avoid continuously restarting a slow render by clicking the same
        // button. New progress resets the delay immediately.
        retryAt = now + Math.min(2000, 240 * 2 ** attempts);
        attempts++;
        return wait(progress, 45);
    }
    return {images, advance};
}
