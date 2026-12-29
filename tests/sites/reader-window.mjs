import assert from 'node:assert/strict';
import { test } from 'node:test';

// Exercise each signed reader through its own DOM and normal controls. Advance
// a virtual clock so even very slow loads need no network access or real delay.
export function checkReaderTiming(name, open) {
    for (const owner of ['image', 'slot']) {
        test(name + ' ignores a temporary URL while a page ' + owner + ' is busy', () => {
            const {bar, render, step, expected} = open(3, 2);
            render(2, 1);
            const img = bar.parentElement.querySelector('img[alt="Page 2"]');
            const loading = owner === 'image' ? img : img.parentElement;
            loading.setAttribute('aria-busy', 'true');
            img.setAttribute('src', expected[1] + '?preview=1');
            let clicks = 0;
            for (const button of bar.children) button.addEventListener('click', () => ++clicks);
            assert.equal(step(0).state, 'wait');
            assert.equal(step(600).state, 'wait');
            assert.equal(clicks, 0);
            loading.setAttribute('aria-busy', 'false');
            img.setAttribute('src', expected[1]);
            assert.deepEqual(step(100).pages, expected);
        });
    }

    test(name + ' can visit a busy page that needs navigation to load', () => {
        const {bar, render, step, expected} = open(3, 2);
        render(2, 1);
        const img = bar.parentElement.querySelector('img[alt="Page 1"]');
        img.setAttribute('aria-busy', 'true');
        img.setAttribute('src', expected[0] + '?preview=1');
        for (let i = 0; i < 15; i++) {
            const result = step(200);
            if (result.state === 'done') {
                assert.deepEqual(result.pages, expected);
                return;
            }
            assert.equal(result.state, 'wait');
        }
        assert.fail('Navigation never resumed');
    });

    for (const copy of ['reader', 'progress controls']) {
        test(name + ' ignores hidden copies of the ' + copy, () => {
            const {bar, step, expected} = open(9, 4);
            const root = bar.closest('.reader, .rpage');
            const wrapper = bar.ownerDocument.createElement('section');
            wrapper.setAttribute('hidden', '');
            if (copy === 'reader') {
                wrapper.appendChild(root.cloneNode(false));
                root.before(wrapper);
            } else {
                const controls = bar.cloneNode(true);
                controls.removeAttribute('id');
                controls.firstElementChild.setAttribute('aria-label',
                    name === 'Comix' ? 'Go to page 99' : 'Page 1 of 99');
                for (const button of controls.children) button.addEventListener('click', () =>
                    assert.fail('Hidden controls must never receive navigation'));
                wrapper.appendChild(controls);
                bar.before(wrapper);
            }
            for (let i = 0; i < 15; i++) {
                const result = step(250);
                if (result.state === 'done') {
                    assert.deepEqual(result.pages, expected);
                    return;
                }
                assert.equal(result.state, 'wait');
            }
            assert.fail('the active reader never completed');
        });
    }

    test(name + ' tracks reused slots through already collected neighbors', () => {
        const {bar, render, step, expected} = open(10, 6);
        render(6, 1);
        const slots = [...bar.parentElement.querySelectorAll('img')].sort((a, b) =>
            a.getAttribute('alt').localeCompare(b.getAttribute('alt')));
        assert.equal(slots.length, 3);
        const buttons = Array.from(bar.children, old => old.cloneNode(true));
        bar.replaceChildren(...buttons);
        let current = 6, pending;
        buttons.forEach((button, i) => button.addEventListener('click', () => {
            current = i + 1;
            const first = Math.min(8, Math.max(current - 1, 1));
            slots.forEach((img, slot) => {
                img.setAttribute('alt', 'Page ' + (first + slot));
                img.closest('[data-page]')?.setAttribute('data-page', first + slot);
            });
            pending = () => slots.forEach((img, slot) => img.setAttribute('src', expected[first + slot - 1]));
        }));
        // The middle window contains pages 3 and 5, which have already
        // been seen in different slots. Their current nodes can move again.
        for (let poll = 0; poll < 35; poll++) {
            const finish = pending;
            const result = step(130);
            if (result.state === 'done') {
                assert.deepEqual(result.pages, expected);
                assert.equal(current, 6);
                return;
            }
            assert.equal(result.state, 'wait');
            if (finish && finish === pending) {
                pending = null;
                finish();
            }
        }
        assert.fail('the three-slot reader did not finish');
    });

    test(name + ' waits for a recycled image to update and allows genuinely repeated artwork', () => {
        const {bar, render, step, expected} = open(3, 1);
        render(1, 0);
        const img = bar.parentElement.querySelector('img');
        const buttons = Array.from(bar.children, old => old.cloneNode(true));
        bar.replaceChildren(...buttons);
        let current = 1;
        buttons.forEach((button, i) => button.addEventListener('click', () => {
            current = i + 1;
            img.setAttribute('alt', 'Page ' + current);
            img.closest('[data-page]')?.setAttribute('data-page', current);
        }));
        step(0);
        step(200);
        assert.equal(current, 2);
        // The label has changed but the old src is still in the DOM.
        assert.equal(step(100).state, 'wait');
        assert.equal(step(600).state, 'wait');
        assert.equal(step(1500).state, 'wait');
        assert.equal(current, 2);
        img.setAttribute('src', expected[1]);
        assert.equal(step(100).state, 'wait');
        assert.equal(current, 3);
        // Page three really uses the same art as page two.
        assert.equal(step(100).state, 'wait');
        assert.equal(step(1200).state, 'wait');
        assert.deepEqual(step(3900).pages, [expected[0], expected[1], expected[1]]);
        assert.equal(current, 1);
    });

    test(name + ' waits when the reader replaces the slot but initially copies the old image', () => {
        const {bar, render, step, expected} = open(4, 1);
        render(1, 0);
        const buttons = Array.from(bar.children, old => old.cloneNode(true));
        bar.replaceChildren(...buttons);
        let current = 1;
        const node = () => bar.parentElement.querySelector('img');
        function replace() {
            const old = node().closest('[data-page]') || node();
            old.replaceWith(old.cloneNode(true));
            node().setAttribute('alt', 'Page ' + current);
            node().closest('[data-page]')?.setAttribute('data-page', current);
        }
        buttons.forEach((button, i) => button.addEventListener('click', () => {
            current = i + 1;
            replace();
        }));
        step(0);
        step(200);
        for (const n of [2, 3, 4]) {
            assert.equal(current, n);
            assert.equal(step(100).state, 'wait');
            replace();
            assert.equal(step(450).state, 'wait');
            assert.equal(current, n);
            node().setAttribute('src', expected[n - 1]);
            const result = step(100);
            if (n === 4) assert.deepEqual(result.pages, expected);
            else assert.equal(result.state, 'wait');
        }
        assert.equal(current, 1);
    });

    test(name + ' accepts simultaneous duplicates and bounds the wait across repeated remounts', () => {
        const {bar, render, step, expected} = open(3, 1);
        render(1, 1);
        const first = bar.parentElement.querySelector('[alt="Page 1"]');
        const second = bar.parentElement.querySelector('[alt="Page 2"]');
        second.setAttribute('src', expected[0]);
        const buttons = Array.from(bar.children, old => old.cloneNode(true));
        bar.replaceChildren(...buttons);
        let current = 1;
        buttons.forEach((button, i) => button.addEventListener('click', () => { current = i + 1; }));
        step(0);
        assert.equal(current, 3);
        first.setAttribute('alt', 'Page 3');
        first.closest('[data-page]')?.setAttribute('data-page', 3);
        assert.equal(step(100).state, 'wait');
        for (let poll = 0; poll < 4; poll++) {
            const old = bar.parentElement.querySelector('[alt="Page 3"]');
            old.replaceWith(old.cloneNode(true));
            assert.equal(step(1000).state, 'wait');
        }
        assert.deepEqual(step(1000).pages, [expected[0], expected[0], expected[0]]);
        assert.equal(current, 1);
    });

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
