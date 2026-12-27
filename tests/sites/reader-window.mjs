import assert from 'node:assert/strict';
import { test } from 'node:test';

// Exercise each signed reader through its own DOM and normal controls. Advance
// a virtual clock so even very slow loads need no network access or real delay.
export function checkReaderTiming(name, open) {
    const count = 21, start = 9;
    for (const mode of ['slow render', 'disabled buttons', 'late neighbors', 'missed click']) {
        test(name + ' reader recovers from ' + mode + ' and restores its starting page', () => {
            const {bar, render, step, expected} = open(count, start);
            let now = 0, pending, lastProgress, changed = 0;
            const moves = [];
            // Replace the fixture's immediate click handlers with a reader
            // whose pending render restarts whenever it is clicked again.
            const buttons = Array.from(bar.children, old => old.cloneNode(true));
            bar.replaceChildren(...buttons);
            const schedule = page => {
                if (mode === 'late neighbors') render(page, 0);
                pending = {page, at: now + (mode === 'slow render' ? 2600 : 140)};
            };
            buttons.forEach((button, i) => {
                if (mode === 'disabled buttons') button.setAttribute('aria-disabled', 'true');
                button.addEventListener('click', () => {
                    assert.notEqual(button.getAttribute('aria-disabled'), 'true');
                    moves.push(i + 1);
                    if (mode !== 'missed click' || moves.length > 1) schedule(i + 1);
                });
            });
            if (mode === 'late neighbors') schedule(start);
            let delay = 0;
            while (now < 60000) {
                now += delay;
                if (pending && now >= pending.at) {
                    render(pending.page);
                    pending = null;
                }
                if (mode === 'disabled buttons' && now >= 10000) {
                    for (const button of buttons) button.removeAttribute('aria-disabled');
                }
                const result = step(delay);
                if (result.state === 'done') {
                    assert.deepEqual(result.pages, expected);
                    assert.equal(moves.at(-1), start);
                    assert.ok(moves.length <= 8, 'too many moves: ' + moves.join(' '));
                    return;
                }
                assert.equal(result.state, 'wait');
                if (result.progress !== lastProgress) {
                    lastProgress = result.progress;
                    changed = now;
                }
                const elapsed = now - changed;
                assert.ok(elapsed < 22000, 'reader stalled on ' + lastProgress);
                delay = Math.max(elapsed >= 5000 ? 400 : elapsed >= 1500 ? 200 : 35, result.retryMs);
            }
            assert.fail('reader did not finish');
        });
    }
}
