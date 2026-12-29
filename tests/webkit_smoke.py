"""Offline WebKit replay for exported scripts and the signed host integration tests."""

import argparse
import base64
import json
from pathlib import Path
import re
import sys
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
({fire, delay, recycle}) => {
    const buttonClass = fire ? 'reader-progress__segment' : 'rpage-progress__seg';
    const active = fire ? 'reader-progress__segment--active' : 'is-active';
    const slots = fire ? 'reader' : 'rpage-main rpage-main--long-strip';
    document.body.innerHTML = '<div class="rpage"><div class="' + slots +
        '"><div id="pictures"></div><div id="bar"></div></div></div>';
    const bar = document.getElementById('bar'), pictures = document.getElementById('pictures');
    const order = Array.from({length: recycle ? 10 : 9}, (_, i) => i + 1);
    const start = recycle ? 6 : 5;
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
        button.className = buttonClass + (i === start ? ' ' + active : '');
        button.setAttribute('aria-label', fire ? 'Page ' + i + ' of ' + order.length : 'Go to page ' + i);
        button.dataset.label = i;
        button.onclick = () => {
            window.moves.push(i);
            clearTimeout(timer);
            if (recycle) {
                // Reuse the same three elements even when a page moves
                // into a different slot. Their URLs lag behind the labels.
                const last = Math.min(order.length, Math.max(i + 1, 3));
                const images = pictures.querySelectorAll('img');
                images.forEach((img, slot) => {
                    img.alt = 'Page ' + (last - slot);
                    img.parentElement.dataset.page = last - slot;
                });
                timer = setTimeout(() => images.forEach((img, slot) => { img.src = url(last - slot); }), delay);
            } else timer = setTimeout(() => render(i), delay);
        };
        bar.appendChild(button);
    }
    render(start);
}
"""


def scripts(slug, action, path):
    fire = slug == "mangafireweb"
    source = BUILD / "webview-test.json" if fire else BUILD / "tests" / (slug + "-scripts.json")
    data = json.loads(source.read_text(encoding="utf-8"))
    script = data["start" if fire else "install"]
    # A partial test run can leave exports from a previous build on disk.
    parts = ["ResponsiveImages"]
    if not fire:
        parts.append("ReaderCore")
    if fire or slug == "comixweb":
        parts.append("PageWindow")
    parts.append("MangaFire" if fire else SITES[slug]["parser"])
    expected = "\n".join((ROOT / "web" / f"{name}.js").read_text(encoding="utf-8") for name in parts)
    if expected not in script.replace("\r\n", "\n"):
        raise ValueError(f"Stale {slug} WebView export. Finish test.ps1 -Source {slug} before running this check.")
    # Replace the sample request only, preserving the signed loader and parser.
    sample = data["options"] if fire else re.search(
        r"window\.__sourceRead = createWebReader\((\{[^\n]+\})\);", script
    ).group(1)
    options = dict(json.loads(sample), action=action, page=1, path=path, chapters=action == "series")
    return script.replace(sample, json.dumps(options), 1), data["next"]


def offline_context(browser, mobile):
    return browser.new_context(
        viewport={"width": 390, "height": 844} if mobile else {"width": 1280, "height": 900},
        device_scale_factor=3 if mobile else 1, has_touch=mobile, is_mobile=mobile,
        service_workers="block", proxy={"server": "http://127.0.0.1:9"},
    )


def load_document(page, address, html, images=True):
    def serve(route):
        request = route.request
        if request.resource_type == "document" and request.url == address:
            # Preserve Unicode even on fixture pages that omit a charset.
            route.fulfill(content_type="text/html; charset=utf-8", body=html.encode("utf-8-sig"))
        elif images and request.resource_type == "image":
            route.fulfill(content_type="image/png", body=PIXEL)
        else:
            route.abort()

    page.route("**/*", serve)
    page.goto(address, wait_until="domcontentloaded", timeout=10000)
    if page.url != address or page.evaluate("document.characterSet") != "UTF-8":
        raise ValueError("Unexpected offline document or encoding")


def bridge(browser):
    """Use one WebKit page per host WebView. Read the same messages as bridge.mjs."""
    context = offline_context(browser, mobile=True)
    pages = {}
    errors = []
    origins = tuple(url + "/" for site in SITES.values() for url in [site["home"], *site.get("mirrors", [])])

    def evaluate(frame):
        if "dispose" in frame:
            pages.pop(frame["dispose"]).close()
            return {"remaining": len(pages)}
        key = frame["id"]
        if key not in pages:
            if not frame["url"].startswith(origins):
                raise ValueError("Unrecognized offline site")
            page = pages[key] = context.new_page()
            page.on("pageerror", lambda exc: errors.append(str(exc)))
            page.on("dialog", lambda dialog: dialog.dismiss())
            load_document(page, frame["url"], frame["html"], frame["images"])
        elif "html" in frame:
            # Simulate a delayed render while keeping the installed reader and its state.
            pages[key].evaluate("""html => {
                const next = new DOMParser().parseFromString(html, 'text/html');
                document.head.replaceWith(next.head);
                document.body.replaceWith(next.body);
            }""", frame["html"])
        value = pages[key].evaluate(frame["script"])
        if errors:
            raise RuntimeError(errors)
        if frame["mode"] == "raw" and isinstance(value, str):
            return {"result": value}
        return {"result": json.dumps(value, ensure_ascii=False, separators=(",", ":"))}

    try:
        for line in sys.stdin:
            try:
                reply = evaluate(json.loads(line))
            except Exception as exc:
                reply = {"error": str(exc)}
            print(json.dumps(reply), flush=True)
        if pages or errors:
            raise RuntimeError(f"WebKit finished with {len(pages)} open pages and errors {errors}")
    finally:
        context.close()


def check(browser, mobile):
    context = offline_context(browser, mobile)
    errors = []
    page = context.new_page()
    page.on("pageerror", lambda exc: errors.append(str(exc)))
    for slug, (folder, series, chapter) in CASES.items():
        spec = SITES[slug]
        archive = "/" + spec["archive"] + ("" if spec["archive"] == "browse" else "/")
        reader = series.rstrip("/") + "/" + chapter
        scenarios = [("catalog", archive), ("series", series), ("reader", reader)]
        if mobile and folder in ("fire", "comix"):
            scenarios.append(("recycle", reader))
        for scenario, path in scenarios:
            recycled = scenario == "recycle"
            action = "reader" if recycled else scenario
            html = fixture(folder, action)
            address = spec["home"] + path
            page.unroute("**/*")
            load_document(page, address, html)
            moving = action == "reader" and folder in ("fire", "comix")
            if moving:
                delay = 900 if recycled else 2300 if mobile else 75
                page.evaluate(READER, {"fire": folder == "fire", "delay": delay, "recycle": recycled})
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
                expected = page.evaluate("window.expectedPages")
                assert result["pages"] == expected, (slug, scenario, result["pages"], page.evaluate("window.moves"))
                assert page.evaluate("window.moves.at(-1)") == (6 if recycled else 5)
            else:
                assert len(result["pages"]) == len(set(result["pages"])) == 3
        print("Phone viewport" if mobile else "Desktop viewport", slug, "passed")
    context.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bridge", action="store_true", help="Serve the Kotlin host tests over stdin and stdout")
    args = parser.parse_args()
    with sync_playwright() as runtime:
        engine = runtime.webkit.launch(headless=True)
        try:
            if args.bridge:
                bridge(engine)
            else:
                print("WebKit", engine.version)
                check(engine, mobile=True)
                check(engine, mobile=False)
        finally:
            engine.close()
