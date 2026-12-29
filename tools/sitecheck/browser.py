"""Short-lived mobile WebKit sessions and bounded, read-only media checks."""

import base64
import http.client
import ipaddress
import json
import re
import socket
import ssl
from time import monotonic
from urllib.parse import urlsplit

from playwright.sync_api import Error as BrowserError, TimeoutError as BrowserTimeout

from . import (COMIX, DISTRICTS, FIRE, SITES, Finding, check_status, require, valid_asset)
from .diagnosis import SIGNALS

# Some readers remove each image on error or wait for onload before advancing.
# Keep layout events working without downloading any artwork in the browser.
PIXEL = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUB"
    "AScY42YAAAAASUVORK5CYII="
)


def network_failure(error):
    """Classify by exception type only. Error messages may contain signed URLs."""
    if isinstance(error, (TimeoutError, BrowserTimeout)):
        return Finding("unverified", "timeout")
    if isinstance(error, socket.gaierror):
        return Finding("unverified", "dns")
    if isinstance(error, ssl.SSLError):
        return Finding("unverified", "tls")
    if isinstance(error, ConnectionError):
        return Finding("unverified", "connection")
    return Finding("unverified", "network")


def preferred_failure(previous, current):
    """Keep refusals and the longest wait when responses finish out of order."""
    if not isinstance(current, Finding):
        current = network_failure(current)
    if previous and previous.details["status"] == "blocked":
        if (current.details["reason"] != "rate_limit" or
                previous.details.get("retry_at", 0) > current.details.get("retry_at", 0)):
            return previous
    return current


def image_kind(data):
    for head, kind in ((b"\xff\xd8\xff", "jpeg"), (b"\x89PNG\r\n\x1a\n", "png"),
                       (b"GIF87a", "gif"), (b"GIF89a", "gif")):
        if data.startswith(head):
            return kind
    if data.startswith(b"RIFF") and data[8:12] == b"WEBP":
        return "webp"
    if data[4:8] == b"ftyp" and data[8:12] in (b"avif", b"avis"):
        return "avif"
    return None


def sample_asset(slug, url, page):
    """Read only a small signature, even if the CDN ignores Range. No redirects."""
    require(valid_asset(slug, url, page), "image_address")
    target = urlsplit(url)
    if not all(ipaddress.ip_address(a[4][0]).is_global
               for a in socket.getaddrinfo(target.hostname, 443, type=socket.SOCK_STREAM)):
        raise Finding("blocked", "address")
    conn = http.client.HTTPSConnection(target.hostname, timeout=10)
    try:
        conn.connect()
        if not ipaddress.ip_address(conn.sock.getpeername()[0]).is_global:
            raise Finding("blocked", "address")
        headers = {"Accept": "image/*", "Range": "bytes=0-63", "User-Agent": "Tachimanga-SiteCheck/1"}
        if slug != COMIX:
            headers["Referer"] = SITES[slug]["home"] + "/"
        conn.request("GET", target.path + ("?" + target.query if target.query else ""), headers=headers)
        with conn.getresponse() as response:
            check_status(response.status, response.getheader("Retry-After"))
            data = response.read(64)
            kind = image_kind(data)
            if not kind:
                # HTTP 200 challenges and maintenance HTML are not proof of a parser bug.
                raise Finding("unverified", "image_response", response.status)
            return {"format": kind, "http": response.status}
    finally:
        conn.close()


def parser_error(message):
    # Website text can contain arbitrary strings. Discard it after classification.
    # A parser can report a bad image on page 403 or a link on page 429.
    # Keep any actual HTTP status elsewhere in the message.
    message = re.sub(r"\bon page \d+\b", "on page", str(message).lower())
    if re.search(r"\b429\b", message) or "too many requests" in message:
        return Finding("blocked", "rate_limit")
    if re.search(r"\b403\b", message) or any(
            word in message for word in ("access", "verification", "refused", "login", "sign in", "captcha")):
        return Finding("blocked", "access")
    if any(word in message for word in ("unavailable", "no longer available", "not found", "failed to load")):
        return Finding("unverified", "unavailable")
    if "redirect" in message or "different chapter" in message:
        return Finding("unverified", "redirect")
    if "unrecognized page address" in message:
        return Finding("review", "image_address")
    if "unrecognized comix chapter link" in message or "invalid chapter link" in message:
        return Finding("review", "chapter_links")
    if "no chapter section was found" in message or "no reader found" in message:
        return Finding("review", "layout")
    if any(word in message for word in ("incomplete", "missing image", "single page", "no readable pages")):
        return Finding("review", "incomplete")
    if any(word in message for word in ("unable to read", "layout changed", "could not read", "invalid chapter")):
        return Finding("review", "parser")
    return Finding("unverified", "response")


class Visit:
    """Isolate a site from the user's browser, other sites and the local model."""

    def __init__(self, browser, slug, fixtures=None, shared=None, mirror=None):
        self.slug = slug
        if mirror is not None and (slug != COMIX or mirror not in SITES[COMIX]["mirrors"]):
            raise ValueError("Only a configured Comix mirror can be checked.")
        self.home = mirror or SITES[slug]["home"]
        self.fixtures = fixtures
        self.shared = shared if shared is not None else {}
        self.allowed = {self.home}
        if slug == FIRE:
            self.allowed.add("https://s.mfcdn.nl")
        kwargs = {"proxy": {"server": "http://127.0.0.1:9"}} if fixtures is not None else {}
        self.context = browser.new_context(viewport={"width": 390, "height": 844}, is_mobile=True,
                                           device_scale_factor=3, has_touch=True, accept_downloads=False,
                                           service_workers="block", **kwargs)
        self.context.route_web_socket("**/*", lambda ws: ws.close())
        self.context.route("**/*", self._route)
        self.page = self.context.new_page()
        self.page.on("popup", lambda popup: popup.close())
        self.page.on("response", self._status)
        self.page.on("requestfailed", self._failed)
        self.page.on("dialog", lambda dialog: dialog.dismiss())
        self.page.set_default_timeout(12000)
        self.failed = None
        self.requests = 0
        self.address = None
        self.html = None

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        self.context.close()

    def evidence(self):
        try:
            numbers = self.page.evaluate(
                "selectors => selectors.map(s => Math.min(10000, document.querySelectorAll(s).length))",
                list(SIGNALS),
            )
        except BrowserError:
            return {}
        if not isinstance(numbers, list) or len(numbers) != len(SIGNALS):
            return {}
        return {key: n for key, n in zip(SIGNALS, numbers) if type(n) is int and 0 <= n <= 10000}

    def stalled(self, action, sample):
        # A timeout alone is not evidence of a redesign. Look for actual links
        # to the selected title, its chapters or numbered images. Return no text.
        if self.failed:
            return self.failed
        visible = self.page.evaluate(r"""([action, sample]) => {
            if (document.querySelector('[aria-busy="true"], input[type="password"], #challenge-stage')) return false;
            if (action === 'reader') {
                return [...document.images].some(img =>
                    (/^Page \d+$/i.test(img.alt) || /^image-\d+$/.test(img.id)) &&
                    !img.closest('[hidden], .ad, .ads, noscript'));
            }
            const base = sample.replace(/\/$/, '');
            return [...document.links].some(a => a.origin === location.origin && (
                action === 'catalog' ? a.pathname.replace(/\/$/, '') === base :
                a.pathname.startsWith(base + '/') && /chapter|\bch[. ]/i.test(a.textContent)));
        }""", [action, sample])
        return Finding("review", "layout") if visible is True else Finding("unverified", "timeout")

    def _allowed(self, request):
        if request.method != "GET":
            return False
        try:
            if request.frame != self.page.main_frame:
                return False
        except BrowserError:
            # Pop-ups and frames that have not been created yet have no owner.
            return False
        if request.resource_type == "document":
            return request.url == self.address
        if self.fixtures is not None or self.slug in DISTRICTS:
            return False
        if request.resource_type not in ("script", "xhr", "fetch", "stylesheet"):
            return False
        return any(request.url.startswith(host + "/") for host in self.allowed)

    def _route(self, route):
        request = route.request
        if request.resource_type == "image" and request.method == "GET":
            return route.fulfill(content_type="image/png", body=PIXEL)
        if not self._allowed(request) or (self.failed and self.failed.details["status"] == "blocked"):
            return route.abort()
        if self.html is not None and request.resource_type == "document":
            return route.fulfill(content_type="text/html; charset=utf-8", body=self.html.encode("utf-8"))
        self.requests += 1
        if self.requests > 80:
            self.failed = Finding("unverified", "request_limit")
            return route.abort()
        return route.continue_()

    def _status(self, response):
        if response.request.resource_type in ("script", "xhr", "fetch", "stylesheet") and response.status >= 400:
            try:
                check_status(response.status, response.headers.get("retry-after"))
            except Finding as problem:
                # Optional styling failures should not redirect a check to a mirror.
                if response.request.resource_type == "stylesheet" and problem.details["reason"] != "rate_limit":
                    return
                self.failed = preferred_failure(self.failed, problem)

    def _failed(self, request):
        if self._allowed(request) and not self.failed:
            self.failed = Finding("unverified", "network")

    def open(self, action, path):
        self.address = self.home + path
        self.failed = None
        self.html = self.fixtures[action] if self.fixtures is not None else self.shared.get(self.address)
        if isinstance(self.html, Finding):
            raise self.html
        try:
            self._open()
        except (BrowserError, Finding, OSError) as error:
            problem = preferred_failure(self.failed, error)
            # Share a failed network visit just like the original response.
            # A local replay error must never overwrite a good shared document.
            if self.slug in DISTRICTS and self.html is None:
                self.shared[self.address] = problem
            raise problem from None

    def _open(self):
        # Inspect the HTTP status before waiting for page scripts. A slow
        # challenge or a rate limit must not be classified as a network timeout.
        started = monotonic()
        response = self.page.goto(self.address, wait_until="commit", timeout=18000)
        if response is None:
            raise Finding("unverified", "network")
        check_status(response.status, response.headers.get("retry-after"))
        if response.headers.get("cf-mitigated") == "challenge":
            raise Finding("blocked", "access", response.status)
        self.page.wait_for_load_state("domcontentloaded", timeout=max(1, 18000 - (monotonic() - started) * 1000))
        if self.page.url != self.address:
            raise Finding("unverified", "redirect")
        if self.page.evaluate("""() => !!document.querySelector('#challenge-running, #challenge-stage, ' +
            '.chapter-login-required, .chapter-protected, form.post-password-form') ||
            /just a moment|checking your browser|attention required|access denied|security verification/i.test(document.title)
            """):
            raise Finding("blocked", "access")
        if self.slug in DISTRICTS and self.html is None:
            if int(response.headers.get("content-length", 0)) > 4_000_000:
                raise Finding("unverified", "size_limit")
            raw = response.body()
            if len(raw) > 4_000_000:
                raise Finding("unverified", "size_limit")
            self.html = raw.decode("utf-8", errors="replace")
            self.shared[self.address] = self.html

    def _poll(self, scripts, action, sample):
        deadline = monotonic() + (2 if self.fixtures is not None else 35 if action == "reader" else 20)
        script = scripts["start"]
        while True:
            if self.failed and self.failed.details["status"] == "blocked":
                raise self.failed
            if self.page.url != self.address:
                raise Finding("unverified", "redirect")
            raw = self.page.evaluate(script)
            if self.failed and self.failed.details["status"] == "blocked":
                raise self.failed
            if raw is None and monotonic() < deadline:
                # The host also reinstalls after a page replaces the script.
                self.page.wait_for_timeout(100)
                script = scripts["start"]
                continue
            if not isinstance(raw, str) or len(raw) > 2_000_000:
                raise Finding("unverified", "response")
            result = json.loads(raw)
            if not isinstance(result, dict):
                raise Finding("unverified", "response")
            if result.get("state") == "done":
                return result
            if result.get("state") == "error":
                problem = parser_error(result.get("message", ""))
                if self.failed and problem.details["status"] != "blocked":
                    raise self.failed
                raise problem
            if result.get("state") != "wait":
                raise Finding("unverified", "response")
            if "verification" in str(result.get("progress", "")):
                raise Finding("blocked", "access")
            if monotonic() >= deadline:
                raise self.stalled(action, sample)
            self.page.wait_for_timeout(min(500, max(50, int(result.get("retryMs", 100)))))
            script = scripts["next"]

    def read(self, packages, slug, action, sample):
        path = urlsplit(self.address).path
        scripts = packages.read(slug, action, path)
        try:
            result = self._poll(scripts, action, sample)
        except (BrowserError, Finding, OSError) as error:
            # A request can be refused during evaluation or while waiting.
            raise preferred_failure(self.failed, error) from None
        if slug in DISTRICTS:
            direct = packages.read(slug, action, path, self.html)
            if direct.get("state") == "error":
                raise parser_error(direct.get("message", ""))
            if action == "catalog":
                require([item["url"] for item in result["items"]] == [item["url"] for item in direct["items"]],
                        "mode_difference")
            elif action == "series":
                # The same links can still display the wrong chapter names or
                # translation groups. Compare them in order on the same document.
                for field, column in (("url", "chapterUrls"), ("name", "chapterNames"),
                                      ("scanlator", "chapterGroups")):
                    require([item[field] for item in result["chapters"]] == direct[column], "mode_difference")
                for key in ("url", "title", "author", "artist"):
                    require(result["info"].get(key) == direct["info"].get(key), "mode_difference")
                require(bool(result["info"].get("cover")) == bool(direct["info"].get("cover")), "mode_difference")
            else:
                require(result["pages"] == direct["pages"], "mode_difference")
        return result
