"""Refresh both Tachimanga indexes and package paths after a signed build."""
import argparse
from dataclasses import dataclass
import gzip
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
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

    @property
    def tag(self):
        prefix = "" if self.slug == MANGAFIRE else self.slug + "-"
        return f"{prefix}v{self.version}"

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


def packages():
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
    return result


def validate_build(pkg):
    checksums = pkg.checksums.read_text(encoding="ascii").splitlines()
    for kind in ("apk", "jar"):
        filename = f"{pkg.stem}.{kind}"
        digest = hashlib.sha256((Path("dist") / filename).read_bytes()).hexdigest()
        if f"{digest}  {filename}" not in checksums:
            raise ValueError(f"Missing or incorrect SHA-256 for {filename}")
    with zipfile.ZipFile(Path("dist") / (pkg.stem + ".jar")) as archive:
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
        # Some older clients resolve paths relative to the repository URL.
        for kind in ("apk", "jar"):
            name = f"{pkg.stem}.{kind}"
            data = (Path("dist") / name).read_bytes()
            copies[Path(kind) / name] = copies[Path(name)] = data
        copies[Path("icon") / (pkg.package + ".png")] = pkg.icon.read_bytes()

    encoded = json.dumps(legacy, separators=(",", ":")).encode("utf-8")
    copies[Path("index.min.json")] = copies[Path("index.tachimanga.json")] = encoded
    copies[Path("index.json")] = json_format.MessageToJson(index, preserving_proto_field_name=True).encode("utf-8")
    copies[Path("index.pb")] = gzip.compress(index.SerializeToString(deterministic=True), mtime=0)
    return copies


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
    parser.add_argument("--check", action="store_true", help="Check all generated files without writing")
    args = parser.parse_args()
    os.chdir(ROOT)
    catalog = packages()
    check_previous(catalog)
    outputs = render(load_schema(), catalog)
    # Validate the whole catalog before changing any published path.
    changed = [path for path, data in outputs.items() if not matches(path, data)]
    if args.check and changed:
        raise ValueError("Stale store files: " + ", ".join(map(str, changed)))
    for path in changed:
        path.parent.mkdir(exist_ok=True)
        path.write_bytes(outputs[path])
    for pkg in catalog:
        print(f"{pkg.name} {pkg.version} ({pkg.code}) | {len(pkg.ids)} source(s) | {pkg.tag}")
    print(f"Verified {len(outputs)} store files. Updated {len(changed)}.")


if __name__ == "__main__":
    main()
