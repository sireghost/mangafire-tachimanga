"""A single, read-only check of the signed extensions in this checkout."""

from datetime import timezone
from email.utils import parsedate_to_datetime
import hashlib
import json
import math
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
from urllib.parse import urlsplit
import zipfile


ROOT = Path(__file__).resolve().parents[2]
RELEASES = json.loads((ROOT / "sources/releases.json").read_bytes())
SITES = json.loads((ROOT / "sources/catalog.json").read_bytes())
FIRE, COMIX, DISTRICT, MERGE, TOON = (
    "mangafireweb", "comixweb", "mangadistrictweb", "mangadistrictmergeweb", "toongodweb",
)
SITES[FIRE] = dict(home="https://mangafire.to", series="title", mirrors=[], name="MangaFire Web")
DISTRICTS = (DISTRICT, MERGE)
STAGES = ("search", "chapters", "cover", "reader", "image")


class Finding(Exception):
    """Only these fixed categories and numeric status codes leave the checker."""

    def __init__(self, status, reason, code=None):
        super().__init__(reason)
        self.details = {"status": status, "reason": reason}
        if code is not None:
            self.details["http"] = code


def require(condition, reason):
    if not condition:
        raise Finding("review", reason)


def retry_deadline(value):
    """Convert a Retry-After header to a UTC timestamp. Never keep raw header text."""
    if not isinstance(value, str) or not 1 <= len(value) <= 80:
        return None
    value = value.strip()
    now = time.time()
    if re.fullmatch(r"[0-9]{1,10}", value):
        delay = int(value)
        return math.ceil(now + delay) if 0 < delay <= 2**31 - 1 else None
    try:
        date = parsedate_to_datetime(value)
        if date.tzinfo is None:
            date = date.replace(tzinfo=timezone.utc)
        until = int(date.timestamp())
        return until if now < until <= now + 2**31 - 1 else None
    except (ValueError, TypeError, OverflowError, OSError):
        return None


def check_status(code, retry_after=None):
    if code == 429 or (code == 503 and retry_after):
        issue = Finding("blocked", "rate_limit", code)
        until = retry_deadline(retry_after)
        if until:
            issue.details["retry_at"] = until
        raise issue
    if code in (401, 403, 407, 451):
        raise Finding("blocked", "access", code)
    if code >= 500 or code in (408, 425):
        raise Finding("unverified", "server", code)
    if code not in (200, 206):
        raise Finding("unverified", "redirect" if 300 <= code < 400 else "unavailable", code)


def search_path(slug):
    # Fixed, non-explicit samples. Never take a URL or reading history as input.
    if slug in (FIRE, COMIX):
        prefix = "languages=en&keyword" if slug == FIRE else "q"
        return f"/browse?{prefix}=Look%20Back&sort=relevance%3Adesc&content_rating=safe"
    return "/?s=Solo%20Leveling&post_type=wp-manga&adult=0"


def valid_path(slug, path, parent=None):
    if not isinstance(path, str) or len(path) > 512:
        return False
    prefix = "/" + SITES[slug]["series"] + "/"
    if parent is None:
        return bool(re.fullmatch(prefix + r"[A-Za-z0-9][A-Za-z0-9_-]*/?", path))
    prefix = parent.rstrip("/") + "/"
    if not path.startswith(prefix):
        return False
    suffix = path[len(prefix):]
    pattern = {
        FIRE: r"chapter/[A-Za-z0-9_-]+/?",
        COMIX: r"\d+[A-Za-z0-9_-]*/?",
    }.get(slug, r"(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+/?")
    return bool(re.fullmatch(pattern, suffix))


def valid_asset(slug, url, page):
    if not isinstance(url, str) or len(url) > 4096 or re.search(r"[\x00-\x20\\#]", url):
        return False
    try:
        parsed = urlsplit(url)
        host, path = parsed.hostname, parsed.path
        if parsed.scheme != "https" or not host or parsed.netloc != host or not path.strip("/"):
            return False
    except ValueError:
        return False
    if not re.fullmatch(r"[a-z0-9-]+(?:\.[a-z0-9-]+)+", host):
        return False
    if re.search(r"(?:^|/)\.{1,2}(?:/|$)|%(?:2f|5c|2e)|/(?:placeholder|loading|transparent|blank)\.\w+$", path, re.I):
        return False
    if slug == FIRE:
        return host == "mangafire.to" or bool(re.fullmatch(r"(?:[a-z0-9-]+\.)*mfcdn\d*\.(?:nl|xyz)", host))
    if slug == COMIX:
        if page:
            return bool(re.fullmatch(r"[a-z0-9-]+\.[a-z0-9-]+\.site", host)) and path.startswith("/hi/") and len(path) > 4
        site = SITES[COMIX]
        return "https://" + host in [site["home"], *site["mirrors"]] and path.startswith("/images/covers/")
    domains = ("toongod.org", "tngcdn.com") if slug == TOON else ("mangadistrict.com",)
    return any(host == root or host.endswith("." + root) for root in domains)


def store_jar(slug):
    entry = RELEASES[slug]
    lang = "all" if slug == FIRE else "en"
    version = entry["version"]
    if not re.fullmatch(r"1\.6\.\d+", version):
        raise ValueError("Invalid version in the release inventory.")
    jar = ROOT / "jar" / f"tachiyomi-{lang}.{slug}-v{version}.jar"
    if hashlib.sha256(jar.read_bytes()).hexdigest() != entry["jar"]:
        raise ValueError(f"{slug} package differs from the release inventory. Run tools/verify_repo.py.")
    return jar


class Packages:
    """One local JVM. Only load the exact JARs named and hashed in releases.json."""

    def __init__(self, cache, slugs):
        cache = cache.resolve()
        java = cache / "jdk/bin/java.exe"
        jars = [store_jar(slug) for slug in slugs]
        jars.extend(cache / name for name in (
            "json.jar", "jsoup-1.17.2.jar", "kotlinc/lib/kotlin-stdlib.jar", "okhttp.jar",
            "okio.jar", "coroutines.jar", "serialization.jar", "serialization-core.jar",
        ))
        archive = cache / "ext-160.aar"
        if not all(path.is_file() for path in [java, *jars, archive]):
            raise RuntimeError("Missing Java dependencies. Run build.ps1 -MetadataOnly first.")
        downloads = json.loads((ROOT / "tools/downloads.json").read_bytes())
        pins = {entry["name"]: entry["sha256"] for entry in downloads}
        for path in (archive, *jars):
            if path.name in pins and hashlib.sha256(path.read_bytes()).hexdigest() != pins[path.name]:
                raise ValueError("Check the build cache integrity.")
        with zipfile.ZipFile(archive) as aar:
            self.library = aar.read("classes.jar")
        self.command = [str(java), "-Xmx128m", "-Dfile.encoding=UTF-8", "-cp",
                        os.pathsep.join(map(str, jars))]

    def __enter__(self):
        self.temp = tempfile.TemporaryDirectory()
        try:
            lib = Path(self.temp.name) / "classes.jar"
            lib.write_bytes(self.library)
            command = [*self.command[:-1], self.command[-1] + os.pathsep + str(lib),
                       str(Path(__file__).with_name("PackageProbe.java"))]
            self.proc = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                         text=True, encoding="utf-8", cwd=ROOT)
        except BaseException:
            self.temp.cleanup()
            raise
        return self

    def __exit__(self, *exc):
        self.proc.stdin.close()
        try:
            self.proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            self.proc.kill()
            self.proc.wait()
        self.proc.stdout.close()
        self.temp.cleanup()

    def read(self, slug, action, path, html=None):
        site = SITES[slug]
        options = dict(action=action, page=1, path=path, chapters=action == "series", fullCovers=True,
                       series=site["series"], origins=[site["home"], *site["mirrors"]])
        if slug == FIRE:
            options.update(language="English", flag="gb")
        request = dict(slug=slug, options=options)
        if html is not None:
            request["html"] = html
        print(json.dumps(request), file=self.proc.stdin, flush=True)
        line = self.proc.stdout.readline()
        if not line:
            raise RuntimeError("The package test process exited.")
        result = json.loads(line)
        if "failure" in result:
            raise RuntimeError("The package test could not load a reader. Check the build cache.")
        return result
