"""Walk a known public search through the chapter list and one reader."""

import hashlib
import http.client
import json
import os
import tempfile
import time
from time import monotonic

from playwright.sync_api import Error as BrowserError

from . import (COMIX, DISTRICT, DISTRICTS, FIRE, MERGE, RELEASES, ROOT, SITES, STAGES, TOON,
               Finding, require, search_path, valid_asset, valid_path)
from .browser import Visit, network_failure, sample_asset


LIMITS = ROOT / "build/sitecheck/limits"
SAMPLES = {
    FIRE: "/title/z19zw-look-back-fujimoto-tatsuki", COMIX: "/title/ke7jv-look-back",
    DISTRICT: "/series/solo-leveling/", MERGE: "/series/solo-leveling/", TOON: "/webtoon/solo-leveling/",
}
TEST_PATHS = {
    FIRE: "/title/abc-example", COMIX: "/title/bb1-ocean",
    DISTRICT: "/series/river/", MERGE: "/series/river/", TOON: "/webtoon/winter-traveler/",
}


def release_key(slug, url):
    """Keep distinct translations and nested volumes, ignoring Comix slug edits."""
    path = url.rstrip("/")
    if slug == COMIX:
        title, _, release = path.rpartition("/")
        number = release.partition("-")[0]
        if number.isdigit():
            path = title + "/" + number
    return hashlib.sha256(path.encode()).hexdigest()


def release_keys(slug, urls):
    keys = [release_key(slug, url) for url in urls]
    require(len(keys) == len(set(keys)), "duplicate_chapters")
    return sorted(keys)


def compare_count(directory, stage, sample, row, *, remember=True, releases=None, slug=None):
    """Track counts and hashed release identities for one fixed public sample."""
    # Older reader references used the exact URL. Recognize them on the
    # next unchanged visit, then use the same release ID as the chapter list.
    exact = hashlib.sha256(sample.encode()).hexdigest()
    key = release_key(slug, sample) if stage == "reader" else exact
    count = row["count"]
    directory.mkdir(exist_ok=True, parents=True)
    target = directory / (stage + ".json")
    try:
        saved = json.loads(target.read_bytes())
    except (FileNotFoundError, ValueError):
        saved = None
    if isinstance(saved, dict) and saved.get("key") in (exact, key):
        previous = saved.get("count")
        if type(previous) is int and 0 < previous <= 100000:
            if count * 5 <= previous * 4:
                # Preserve the last complete baseline through repeated failures.
                # A genuine publication change still warrants a manual check.
                row.update(status="review", reason="count_drop", previous=previous)
                return
            # A site can replace old chapter URLs while keeping the same
            # count. Ignore ordering and never promote a suspect new baseline.
            known = saved.get("releases")
            comparable = (releases is not None and isinstance(known, list) and len(known) == previous
                          and all(isinstance(item, str) and len(item) == 64 for item in known))
            if comparable:
                missing = len(set(known).difference(releases))
                if missing * 5 >= previous:
                    row.update(status="review", reason="release_change", missing=missing, previous=previous)
                    return
            # Add hashes to an existing count-only file on the next full check.
            if count < previous or count == previous and (releases is None or comparable):
                if saved["key"] == key:
                    return
                # Only the reader key changed. Keep the higher reference.
                count = previous
    if not remember:
        return
    snapshot = {"key": key, "count": count}
    if releases is not None:
        snapshot["releases"] = releases
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=directory, delete=False) as out:
        json.dump(snapshot, out)
    os.replace(out.name, target)


def fixtures_for(slug):
    if slug == FIRE:
        return {
            "catalog": """<section class="results"><a href="/title/abc-example" title="Example">
                <img src="/images/poster/test.jpg"></a></section>""",
            "series": """<div class="hero"><h1>Example</h1><img src="/images/poster/test.jpg"></div>
                <section class="chapters"><div class="chapters__toolbar">
                <button aria-label="Language: English">English</button></div>
                <div class="chapters__list" aria-busy="false"><div class="chapter">
                <a class="chapter__num" href="/title/abc-example/chapter/one">
                <span class="chapter__label">Ch. 1</span></a></div></div></section>""",
            "reader": """<main class="reader"><button class="reader-progress__segment"
                aria-label="Page 1 of 1"></button><img class="reader-page__image" alt="Page 1"
                src="https://mfcdn.nl/mf/test.webp"></main>""",
        }
    folder = "district" if slug in DISTRICTS else "comix" if slug == COMIX else "toongod"
    archive = "catalog" if folder == "district" else "archive"
    return {action: (ROOT / "tests/sites" / folder / f"{name}.html").read_text(encoding="utf-8")
            for action, name in (("catalog", archive), ("series", "series"), ("reader", "reader"))}


def find_sample(items, path):
    if not items:
        raise Finding("unverified", "sample_missing")
    # Do not silently follow the first result after a rename, changed sort or removal.
    for item in items:
        if item.get("url") == path and item.get("title", "").strip():
            return item
    raise Finding("unverified", "sample_missing")


def check_series(slug, payload, path):
    info = payload["info"]
    require(info["url"].rstrip("/") == path.rstrip("/") and info["title"].strip(), "series_identity")
    if slug == MERGE:
        require(info.get("author", "").strip(), "credits")
    chapters = [row["url"] for row in payload["chapters"]]
    require(chapters and all(valid_path(slug, url, path) for url in chapters), "chapter_links")
    require(len(chapters) == len(set(chapters)), "duplicate_chapters")
    return chapters


def check_pages(slug, payload):
    pages = payload["pages"]
    require(0 < len(pages) <= 5000 and all(valid_asset(slug, url, True) for url in pages), "image_address")
    require(len(set(pages)) == len(pages), "duplicate_images")
    return pages


def check_stage(result, stage, examine):
    started = monotonic()
    try:
        value, facts = examine()
        details = {"status": "pass", **facts}
    except Finding as problem:
        details = dict(problem.details)
        value = None
    except (OSError, BrowserError, http.client.HTTPException) as error:
        details, value = network_failure(error).details, None
    except (ValueError, KeyError, TypeError, AttributeError, IndexError):
        details, value = {"status": "unverified", "reason": "response"}, None
    result[stage] = dict(details, ms=round((monotonic() - started) * 1000))
    return value


def inspect(browser, packages, slug, shared, fixtures=None, *, mirror=None):
    offline = fixtures is not None
    path = (TEST_PATHS if offline else SAMPLES)[slug]
    stages = {name: {"status": "skipped"} for name in STAGES}
    report = {"version": RELEASES[slug]["version"], "checks": stages}
    if slug in DISTRICTS:
        report["parsers"] = ["direct", "webview"]
    else:
        report["parsers"] = ["webview"]

    def asset(url, page):
        require(valid_asset(slug, url, page), "image_address")
        if offline:
            return True, {"sample": "address_only"}
        key = ("media", slug if slug not in DISTRICTS else DISTRICT, page, url)
        if key not in shared:
            try:
                shared[key] = sample_asset(slug, url, page)
            except Finding as problem:
                shared[key] = problem
            except (OSError, http.client.HTTPException) as error:
                # Both District packages use the same media. Share failures
                # for this run too, without retaining raw exception messages.
                shared[key] = network_failure(error)
        if isinstance(shared[key], Finding):
            raise shared[key]
        return True, shared[key]

    with Visit(browser, slug, fixtures, shared, mirror) as session:
        def search():
            session.open("catalog", search_path(slug))
            items = session.read(packages, slug, "catalog", path)["items"]
            require(valid_path(slug, path), "series_identity")
            return find_sample(items, path), {"count": len(items)}

        def chapters():
            session.open("series", path)
            data = session.read(packages, slug, "series", path)
            urls = check_series(slug, data, path)
            return (urls[0], data["info"].get("cover"), release_keys(slug, urls)), {"count": len(urls)}

        def reader():
            session.open("reader", series[0] + ("?style=list" if slug in DISTRICTS else ""))
            pages = check_pages(slug, session.read(packages, slug, "reader", path))
            return pages[0], {"count": len(pages)}

        def cover():
            require(valid_asset(slug, item.get("cover"), False), "catalog_cover")
            return asset(series[1] if series else item.get("cover"), False)

        def run(stage, examine):
            value = check_stage(stages, stage, examine)
            if value and not offline and stage in ("chapters", "reader"):
                identity = path if stage == "chapters" else series[0]
                trusted = stage == "chapters" or stages["chapters"]["status"] == "pass"
                compare_count(ROOT / "build/sitecheck/counts" / slug, stage, identity, stages[stage], slug=slug,
                              remember=mirror is None and trusted, releases=value[2] if stage == "chapters" else None)
            if stages[stage]["status"] == "review":
                stages[stage]["elements"] = session.evidence()
            return value

        item = run("search", search)
        if item:
            catalog_evidence = session.evidence() if not valid_asset(slug, item.get("cover"), False) else None
            series = run("chapters", chapters)
            if stages["chapters"]["status"] != "blocked":
                run("cover", cover)
                if catalog_evidence is not None:
                    stages["cover"]["elements"] = catalog_evidence
            if series and stages["cover"].get("reason") != "rate_limit":
                first = run("reader", reader)
                if first:
                    run("image", lambda: asset(first, True))
    return report


def connection_issue(checks):
    """Only try another configured domain for a connection failure or server outage."""
    if any(row["status"] in ("review", "blocked") for row in checks.values()):
        return False
    return any(checks[stage].get("reason") in ("network", "dns", "connection", "timeout", "server") and
               checks[stage]["status"] == "unverified" for stage in ("search", "chapters", "reader"))


def saved_limit(target):
    """Only accept an unexpired numeric deadline. Discard invalid local state."""
    try:
        with target.open("rb") as saved:
            data = saved.read(11)
    except FileNotFoundError:
        return 0
    if data.isdigit() and len(data) <= 10:
        until = int(data)
        now = time.time()
        if now < until <= now + 2**31:
            return until
    return 0


def inspect_live(browser, packages, slug, shared, *, mirror=None):
    # The two MangaDistrict sources share an origin. Comix domains are separate.
    origin = mirror or SITES[slug]["home"]
    target = LIMITS / (hashlib.sha256(origin.encode()).hexdigest() + ".txt")
    until = saved_limit(target)
    if until:
        stages = {name: {"status": "skipped"} for name in STAGES}
        stages["search"] = {"status": "blocked", "reason": "rate_limit", "retry_at": until}
        return {"version": RELEASES[slug]["version"], "checks": stages}

    report = inspect(browser, packages, slug, shared, mirror=mirror)
    now = time.time()
    until = max((row["retry_at"] for row in report["checks"].values()
                 if row.get("reason") == "rate_limit" and type(row.get("retry_at")) is int
                 and now < row["retry_at"] <= now + 2**31), default=0)
    if until and until > saved_limit(target):
        LIMITS.mkdir(exist_ok=True, parents=True)
        with tempfile.NamedTemporaryFile(dir=LIMITS, delete=False) as out:
            out.write(str(until).encode("ascii"))
        os.replace(out.name, target)
    return report


def check_source(browser, packages, slug, shared, offline):
    """Keep the original result. Recommend a mirror only if all five steps work."""
    if offline:
        return inspect(browser, packages, slug, shared, fixtures_for(slug))
    result = inspect_live(browser, packages, slug, shared)
    if slug != COMIX or not connection_issue(result["checks"]):
        return result
    result["mirrors"] = {}
    for mirror in SITES[COMIX]["mirrors"]:
        # A fresh context isolates cookies. Never forward a user search or library data.
        checks = inspect_live(browser, packages, slug, {}, mirror=mirror)["checks"]
        domain = mirror.removeprefix("https://")
        result["mirrors"][domain] = checks
        if all(checks[key]["status"] == "pass" for key in STAGES):
            result["working_mirror"] = domain
            break
        if not connection_issue(checks):
            break
    return result
