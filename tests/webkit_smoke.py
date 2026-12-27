"""Optional WebKit replay of the scripts exported by test.ps1 -Source all."""

import base64
import json
from pathlib import Path
import re
from time import monotonic

from playwright.sync_api import sync_playwright


ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / "build"
FIXTURES = ROOT / "tests" / "sites"
SITES = json.loads((ROOT / "sources/catalog.json").read_text(encoding="utf-8"))
SITES["mangafireweb"] = dict(home="https://mangafire.to", archive="browse")
# Documents and images are served by the test. Block every other request.
PIXEL = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUB"
    "AScY42YAAAAASUVORK5CYII="
)
DISTRICT = ("district", "/series/river/", "chapter-9-5/")
CASES = {
    "comixweb": ("comix", "/title/bb1-ocean", "1004-chapter-7"),
    "mangadistrictweb": DISTRICT,
    "mangadistrictmergeweb": DISTRICT,
    "toongodweb": ("toongod", "/webtoon/winter-traveler/", "chapter-7/"),
    "mangafireweb": ("fire", "/title/abc-example", "chapter/one"),
}


def fixture(folder, action):
    if folder == "fire":
        return {
            "catalog": """
                <section class="results"><a href="/title/abc-example" title="Example">
                <picture><source media="print" srcset="/print.jpg 4x">
                <source media="screen" srcset="/small.jpg 1x, /large.jpg 3x">
                <img src="/small.jpg"></picture></a></section>""",
            "series": """
                <div class="hero"><h1>Example</h1></div>
                <section class="chapters"><div class="chapters__toolbar">
                <button aria-label="Language: English">English</button></div>
                <div class="chapters__list" aria-busy="false"><div class="chapter">
                <a class="chapter__num" href="/title/abc-example/chapter/one">
                <span class="chapter__label">Ch. 1</span></a></div></div></section>""",
            "reader": "<main></main>",
        }[action]
    name = "archive" if action == "catalog" and folder != "district" else action
    return (FIXTURES / folder / (name + ".html")).read_text(encoding="utf-8")


# Timers run in the actual engine. A redundant click resets the timer, just
# like a site that cancels a previous render after navigation. Only three
# numbered slots are mounted, and the controls run in reverse order.
READER = r"""
({fire, delay}) => {
    const buttonClass = fire ? 'reader-progress__segment' : 'rpage-progress__seg';
    const active = fire ? 'reader-progress__segment--active' : 'is-active';
    const slots = fire ? 'reader' : 'rpage-main rpage-main--long-strip';
    document.body.innerHTML = '<div class="rpage"><div class="' + slots +
        '"><div id="pictures"></div><div id="bar"></div></div></div>';
    const bar = document.getElementById('bar'), pictures = document.getElementById('pictures');
    const order = [1, 2, 3, 4, 5, 6, 7, 8, 9];
    const url = i => (fire ? 'https://mfcdn.nl/mf/' : 'https://abc.example.site/hi/') + i + '.webp';
    window.expectedPages = order.map(url);
    window.moves = [];
    function render(page) {
        pictures.innerHTML = order.filter(i => Math.abs(i - page) <= 1).reverse().map(i =>
            '<div class="rpage-page" data-page="' + i + '"><img class="' +
            (fire ? 'reader-page__image' : 'rpage-page__img') + '" alt="Page ' + i +
            '" src="' + url(i) + '"></div>').join('');
    }
    let timer;
    for (const i of [...order].reverse()) {
        const button = document.createElement('button');
        button.className = buttonClass + (i === 5 ? ' ' + active : '');
        button.setAttribute('aria-label', fire ? 'Page ' + i + ' of 9' : 'Go to page ' + i);
        button.dataset.label = i;
        button.onclick = () => {
            window.moves.push(i);
            clearTimeout(timer);
            timer = setTimeout(() => render(i), delay);
        };
        bar.appendChild(button);
    }
    render(5);
}
"""


def scripts(slug, action, path):
    fire = slug == "mangafireweb"
    source = BUILD / "webview-test.json" if fire else BUILD / "tests" / (slug + "-scripts.json")
    data = json.loads(source.read_text(encoding="utf-8"))
    script = data["start" if fire else "install"]
    # Replace the sample request only, preserving the signed loader and parser.
    sample = data["options"] if fire else re.search(
        r"window\.__sourceRead = createWebReader\((\{[^\n]+\})\);", script
    ).group(1)
    options = dict(json.loads(sample), action=action, page=1, path=path, chapters=action == "series")
    return script.replace(sample, json.dumps(options), 1), data["next"]


def check(browser, mobile):
    context = browser.new_context(
        viewport={"width": 390, "height": 844} if mobile else {"width": 1280, "height": 900},
        device_scale_factor=3 if mobile else 1, has_touch=mobile, is_mobile=mobile,
        service_workers="block", proxy={"server": "http://127.0.0.1:9"},
    )
    errors = []

    def serve(route):
        request = route.request
        if request.resource_type == "document" and request.url == address:
            route.fulfill(content_type="text/html; charset=utf-8", body=html)
        elif request.resource_type == "image":
            route.fulfill(content_type="image/png", body=PIXEL)
        else:
            route.abort()

    context.route("**/*", serve)
    page = context.new_page()
    page.on("pageerror", lambda exc: errors.append(str(exc)))
    for slug, (folder, series, chapter) in CASES.items():
        spec = SITES[slug]
        archive = "/" + spec["archive"] + ("" if spec["archive"] == "browse" else "/")
        for action, path in [("catalog", archive), ("series", series), ("reader", series.rstrip("/") + "/" + chapter)]:
            html = fixture(folder, action)
            address = spec["home"] + path
            page.goto(address, timeout=10000)
            moving = action == "reader" and folder in ("fire", "comix")
            if moving:
                page.evaluate(READER, {"fire": folder == "fire", "delay": 2300 if mobile else 75})
            start, step = scripts(slug, action, path)
            deadline = monotonic() + 22
            result = json.loads(page.evaluate(start))
            while result["state"] == "wait" and monotonic() < deadline:
                page.wait_for_timeout(result["retryMs"])
                result = json.loads(page.evaluate(step))
            assert result["state"] == "done" and not errors, (slug, action, result, errors)
            if action == "catalog":
                assert len(result["items"]) == (1 if folder == "fire" else 2)
                if folder == "fire":
                    assert "/large.jpg?" in result["items"][0]["cover"]
            elif action == "series":
                assert result["info"]["url"] == series
                rows = result["chapters"]
                assert len(rows) == len({row["url"] for row in rows}) == (1 if folder == "fire" else 4)
            elif moving:
                assert result["pages"] == page.evaluate("window.expectedPages")
                assert page.evaluate("window.moves.at(-1)") == 5
            else:
                assert len(result["pages"]) == len(set(result["pages"])) == 3
        print("Phone viewport" if mobile else "Desktop viewport", slug, "passed")
    context.close()


if __name__ == "__main__":
    with sync_playwright() as runtime:
        engine = runtime.webkit.launch(headless=True)
        print("WebKit", engine.version)
        check(engine, mobile=True)
        check(engine, mobile=False)
        engine.close()
