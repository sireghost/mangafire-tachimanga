"""Refresh both Tachimanga indexes and package paths after a signed build."""
import argparse
from dataclasses import dataclass, replace
from datetime import date
import gzip
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import urllib.request
import xml.etree.ElementTree as ET
import zipfile
import zlib
from google.protobuf import json_format


ROOT = Path(__file__).resolve().parents[1]
SCHEMA_REVISION = "1284757b37c4acacd448faddceb532742bc5dcb9"
BINDINGS_HASH = "e01c8e15d74d73563b516fcbbb5e29d8456f57795420692189c8d4262a210715"
REPOSITORY = "sireghost/mangafire-tachimanga"
BASE = f"https://raw.githubusercontent.com/{REPOSITORY}/master"
RELEASES = f"https://github.com/{REPOSITORY}/releases/download"
ANDROID = "{http://schemas.android.com/apk/res/android}"
RELEASE_RECORD = Path("sources/releases.json")
FORMATS = ("apk", "jar")
STORE_TAG = re.compile(r"store-([0-9]{4})\.([0-9]{2})\.([0-9]{2})(?:-[1-9][0-9]*)?")


def load_schema():
    # Keiyoushi adds Resources.jarUrl (501) to the upstream schema.
    path = ROOT / "build" / "index_pb2.py"
    if not path.exists():
        path.parent.mkdir(exist_ok=True)
        url = f"https://raw.githubusercontent.com/keiyoushi/extensions-source/{SCHEMA_REVISION}/.github/scripts/index_pb2.py"
        with urllib.request.urlopen(url, timeout=30) as response:
            data = response.read()
        if hashlib.sha256(data).hexdigest() != BINDINGS_HASH:
            raise ValueError("Unexpected repository schema download")
        path.write_bytes(data)
    if hashlib.sha256(path.read_bytes()).hexdigest() != BINDINGS_HASH:
        raise ValueError("Unexpected local repository schema")
    spec = importlib.util.spec_from_file_location("index_pb2", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


# MangaFire's seven languages share a package and a version in AndroidManifest.xml.
# Keep the registration order and source IDs of the original store.
MANGAFIRE = "mangafireweb"
MANGAFIRE_IDS = {
    "en": "7405724706322036032",
    "es": "3954874406676336817",
    "es-419": "2651024887315789757",
    "fr": "6925111954441856720",
    "ja": "8041455501016082590",
    "pt": "8171461724784328974",
    "pt-BR": "3457576080538999282",
}


@dataclass(frozen=True)
class Package:
    slug: str
    name: str
    version: str
    home: str
    ids: dict[str, str]
    tag: str = ""
    digests: dict[str, str] | None = None

    @property
    def language(self):
        return "all" if len(self.ids) > 1 else next(iter(self.ids))

    @property
    def package(self):
        return f"eu.kanade.tachiyomi.extension.{self.language}.{self.slug}"

    @property
    def code(self):
        if not re.fullmatch(r"1\.6\.\d{1,3}", self.version):
            raise ValueError(f"Invalid extension version {self.version}")
        return 106000 + int(self.version.split(".")[-1])

    @property
    def stem(self):
        return f"tachiyomi-{self.language}.{self.slug}-v{self.version}"

    def file(self, kind):
        return Path(kind) / f"{self.stem}.{kind}"

    def input_file(self, kind):
        # A fresh checkout contains one signed copy of each file. Only new
        # versions are read from the ignored local build directory.
        path = self.file(kind)
        return path if self.digests is not None else Path("dist") / path.name

    @property
    def checksums(self):
        prefix = "" if self.slug == MANGAFIRE else self.slug + "-"
        return Path("dist") / (prefix + "SHA256SUMS.txt")

    @property
    def icon(self):
        return Path("art") / (self.slug.removesuffix("web") + "-web.png")

    def manifest(self):
        if self.slug == MANGAFIRE:
            return Path("AndroidManifest.xml").read_bytes()
        template = Path("sources/AndroidManifest.xml.in").read_bytes().decode("utf-8")
        return (template.replace("__PACKAGE__", self.package).replace("__VERSION__", self.version)
                .replace("__CODE__", str(self.code)).replace("__NAME__", self.name).encode("utf-8"))

    def listing(self):
        return {
            "name": f"Tachiyomi: {self.name}", "pkg": self.package, "apk": self.stem + ".apk",
            "lang": self.language, "code": self.code, "version": self.version, "nsfw": 1,
            "hasReadme": 0, "hasChangelog": 0,
            "sources": [
                {"name": self.name, "lang": lang, "id": value, "baseUrl": self.home, "versionId": 1}
                for lang, value in self.ids.items()
            ],
        }


def packages(release=None):
    original = ET.parse("AndroidManifest.xml").getroot()
    result = [Package(MANGAFIRE, "MangaFire Web", original.get(ANDROID + "versionName"),
                      "https://mangafire.to", MANGAFIRE_IDS)]
    sites = json.loads(Path("sources/catalog.json").read_bytes())
    for slug, spec in sorted(sites.items()):
        if not re.fullmatch("[a-z0-9]+web", slug) or slug == MANGAFIRE:
            raise ValueError(f"Unexpected extension slug {slug}")
        result.append(Package(slug, spec["name"], spec["version"], spec["home"], {"en": spec["id"]}))
    ids = [value for pkg in result for value in pkg.ids.values()]
    if len(set(ids)) != len(ids) or not all(str(int(i)) == i and 0 < int(i) < 2**63 for i in ids):
        raise ValueError("Invalid or duplicate source ID")
    records = json.loads(RELEASE_RECORD.read_bytes()) if RELEASE_RECORD.exists() else {}
    return [assign_release(pkg, records.get(pkg.slug), release) for pkg in result]


def check_tag(tag):
    match = STORE_TAG.fullmatch(tag)
    if not match:
        raise ValueError(f"Invalid store release tag: {tag}")
    date(*map(int, match.groups()))


def assign_release(pkg, record, release):
    if record and record["version"] == pkg.version and release != record["tag"]:
        tag = record["tag"]
        digests = {kind: record[kind] for kind in FORMATS}
    else:
        tag = release or ""
        digests = None
    if tag:
        check_tag(tag)
    return replace(pkg, tag=tag, digests=digests)


def release_group(catalog, tag):
    """Allow iteration on an uncommitted group, never recycle a published tag."""
    check_tag(tag)
    group = [pkg for pkg in catalog if pkg.tag == tag and pkg.digests is None]
    if not group:
        raise ValueError("No version changes for this release")
    if subprocess.check_output(["git", "tag", "--list", tag]).strip():
        raise ValueError(f"Release tag {tag} already exists")
    # A shallow checkout can lack the current release tag. Compare against
    # the committed index as well as the working copy being regenerated.
    current = json.loads(subprocess.check_output(["git", "show", "HEAD:index.min.json"]))
    previous = {item["pkg"]: item["code"] for item in current}
    for pkg in group:
        if previous.get(pkg.package, 0) >= pkg.code:
            raise ValueError(f"Increment the version before rebuilding {pkg.name}")
    return group


def validate_build(pkg):
    if not pkg.tag:
        raise ValueError(f"New {pkg.name} version requires --release store-YYYY.MM.DD")
    checksums = pkg.checksums.read_text(encoding="ascii").splitlines() if pkg.digests is None else []
    for kind in FORMATS:
        path = pkg.input_file(kind)
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        if pkg.digests is None:
            valid = f"{digest}  {path.name}" in checksums
        else:
            valid = digest == pkg.digests[kind]
        if not valid:
            raise ValueError(f"Missing or incorrect SHA-256 for {path.name}")
    with zipfile.ZipFile(pkg.input_file("jar")) as archive:
        manifest = archive.read("AndroidManifest.xml")
    if manifest != pkg.manifest():
        raise ValueError(f"Rebuild {pkg.name} with the current XML manifest")
    root = ET.fromstring(manifest)
    meta = {item.attrib[ANDROID + "name"]: item.attrib[ANDROID + "value"]
            for item in root.findall("application/meta-data")}
    if (root.get("package") != pkg.package or root.get(ANDROID + "versionCode") != str(pkg.code)
            or root.get(ANDROID + "versionName") != pkg.version or meta["tachiyomix.name"] != pkg.name
            or meta["tachiyomix.extensionLib"] != "1.6" or meta["tachiyomix.contentWarning"] != "1"
            or meta["tachiyomi.extension.nsfw"] != "1"):
        raise ValueError(f"Unexpected metadata for {pkg.name}")
    if not pkg.icon.read_bytes().startswith(b"\x89PNG\r\n\x1a\n"):
        raise ValueError(f"Missing PNG for {pkg.name}")


def render(schema, catalog):
    repo = json.loads(Path("repo.json").read_bytes())["meta"]
    index = schema.Index(name=repo["name"], badgeLabel="MF", signingKey=repo["signingKeyFingerprint"],
                         iconUrl=f"{BASE}/art/mangafire-web.png")
    index.contact.website = repo["website"]
    legacy = []
    copies = {}
    records = {}
    for pkg in catalog:
        validate_build(pkg)
        legacy.append(pkg.listing())
        extension = index.extensionList.extensions.add(
            name=pkg.name, packageName=pkg.package, versionCode=pkg.code, versionName=pkg.version,
            extensionLib="1.6", contentWarning=schema.CONTENT_WARNING_MIXED,
        )
        release = f"{RELEASES}/{pkg.tag}/{pkg.stem}"
        extension.resources.apkUrl = release + ".apk"
        extension.resources.jarUrl = release + ".jar"
        extension.resources.iconUrl = f"{BASE}/{pkg.icon.as_posix()}"
        for lang, source_id in pkg.ids.items():
            extension.sources.add(id=int(source_id), name=pkg.name, language=lang, homeUrl=pkg.home)
        # Legacy stores resolve apk/<name> and jar/<name>. The protobuf
        # store links to immutable release assets. No root copies are needed.
        record = {"version": pkg.version, "tag": pkg.tag}
        for kind in FORMATS:
            data = pkg.input_file(kind).read_bytes()
            copies[pkg.file(kind)] = data
            record[kind] = hashlib.sha256(data).hexdigest()
        records[pkg.slug] = record
        copies[Path("icon") / (pkg.package + ".png")] = pkg.icon.read_bytes()

    encoded = json.dumps(legacy, separators=(",", ":")).encode("utf-8")
    copies[Path("index.min.json")] = copies[Path("index.tachimanga.json")] = encoded
    copies[Path("index.json")] = json_format.MessageToJson(index, preserving_proto_field_name=True).encode("utf-8")
    copies[Path("index.pb")] = gzip.compress(index.SerializeToString(deterministic=True), mtime=0)
    copies[RELEASE_RECORD] = (json.dumps(records, indent=2) + "\n").encode("utf-8")
    return copies


def checksum_lines(pkg):
    for kind in FORMATS:
        path = pkg.file(kind)
        yield f"{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.name}"


def obsolete_packages(tracked, catalog):
    """Only retire versioned outputs owned by this store, never arbitrary files."""
    expected = {pkg.file(kind).as_posix() for pkg in catalog for kind in FORMATS}
    names = "|".join(re.escape(f"{pkg.language}.{pkg.slug}") for pkg in catalog)
    managed = re.compile(rf"(?:(?:apk|jar|dist)/)?tachiyomi-(?:{names})-v1\.6\.\d+\.(?:apk|jar)")
    sums = {pkg.checksums.as_posix() for pkg in catalog}
    return sorted(path for path in tracked if path not in expected and (managed.fullmatch(path) or path in sums))


def check_package_paths(tracked, catalog, location):
    """Verify the repository listing independently of ignored local copies."""
    tracked = set(tracked)
    stale = obsolete_packages(tracked, catalog)
    expected = {pkg.file(kind).as_posix() for pkg in catalog for kind in FORMATS}
    missing = sorted(expected - tracked)
    if stale or missing:
        detail = []
        if stale:
            detail.append(f"{len(stale)} obsolete package paths including {stale[0]}")
        if missing:
            detail.append(f"{len(missing)} missing package paths including {missing[0]}")
        raise ValueError(f"{location} has {', '.join(detail)}. Review tools/update_repo.py --stage.")


def tracked_files():
    return subprocess.check_output(["git", "ls-files", "-z"]).decode().split("\0")


def stage_outputs(outputs, catalog):
    # Keep old files locally. Upgrade tests obtain archived builds from
    # earlier commits, even when their GitHub releases have been retired.
    stale = obsolete_packages(tracked_files(), catalog)
    if stale:
        subprocess.run(["git", "rm", "--quiet", "--cached", "--", *stale], check=True)
    subprocess.run(["git", "add", "--force", "--", *(path.as_posix() for path in outputs)], check=True)
    check_package_paths(tracked_files(), catalog, "Git index")
    print(f"Staged current store files. Retired {len(stale)} old paths from Git only.")


def check_previous(catalog):
    path = Path("index.min.json")
    if not path.exists():
        return
    entries = json.loads(path.read_bytes())
    by_package = {pkg.package: pkg for pkg in catalog}
    for old in entries:
        pkg = by_package.get(old["pkg"])
        if pkg is None or old["code"] > pkg.code:
            raise ValueError(f"Package removal or downgrade for {old['pkg']}")
        if any(pkg.ids.get(s["lang"]) != str(s["id"]) for s in old["sources"]):
            raise ValueError(f"Existing source ID changed in {pkg.name}")
        if old["code"] == pkg.code and old != pkg.listing():
            raise ValueError(f"Listing changed without a version bump for {pkg.name}")


def matches(path, data):
    if not path.is_file():
        return False
    current = path.read_bytes()
    if current == data:
        return True
    if path.suffix == ".pb":
        # Python versions and operating systems can write different gzip
        # headers for the same deterministic protobuf payload.
        try:
            return gzip.decompress(current) == gzip.decompress(data)
        except (OSError, EOFError, zlib.error):
            return False
    return False


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--check", action="store_true", help="Check all generated files without writing")
    mode.add_argument("--stage", action="store_true", help="Stage current store files and untrack old installers")
    parser.add_argument("--release", help="Group newly built versions under one store-YYYY.MM.DD[-N] tag")
    args = parser.parse_args()
    os.chdir(ROOT)
    catalog = packages(args.release)
    group = release_group(catalog, args.release) if args.release is not None else []
    check_previous(catalog)
    outputs = render(load_schema(), catalog)
    # Validate the whole catalog before changing any published path.
    changed = [path for path, data in outputs.items() if not matches(path, data)]
    if args.check and changed:
        raise ValueError("Stale store files: " + ", ".join(map(str, changed)))
    if args.check and (ROOT / ".git").exists():
        check_package_paths(tracked_files(), catalog, "Git index")
    for path in changed:
        path.parent.mkdir(exist_ok=True)
        path.write_bytes(outputs[path])
    if group and not args.check:
        sums = Path("build") / args.release / "SHA256SUMS.txt"
        sums.parent.mkdir(parents=True, exist_ok=True)
        sums.write_bytes("".join(line + "\n" for pkg in group for line in checksum_lines(pkg)).encode("ascii"))
        print(f"Release checksums: {sums}")
    if args.stage:
        stage_outputs(outputs, catalog)
    for pkg in catalog:
        print(f"{pkg.name} {pkg.version} ({pkg.code}) | {len(pkg.ids)} source(s) | {pkg.tag}")
    print(f"Verified {len(outputs)} store files. Updated {len(changed)}.")


if __name__ == "__main__":
    main()
