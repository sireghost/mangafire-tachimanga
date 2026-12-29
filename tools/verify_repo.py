"""Verify an update before switching branches and again through the public store."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import gzip
import json
import os
from pathlib import Path
import re
import subprocess
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

from google.protobuf import json_format

from tool_cache import default_cache
from update_repo import (
    ANDROID, BASE, FORMATS, RELEASES, REPOSITORY, ROOT, STORE_TAG, check_package_paths,
    checksum_lines, load_schema, packages, tracked_files, validate_build,
)

BRANCHES = ("master", "repo", "legacy")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def entries_by_package(index):
    entries = list(index.extensionList.extensions)
    result = {entry.packageName: entry for entry in entries}
    require(entries and len(result) == len(entries), "Empty store or repeated package")
    ids = [s.id for entry in entries for s in entry.sources]
    require(len(ids) == len(set(ids)) and all(i > 0 for i in ids), "Invalid or duplicate source ID")
    for entry in entries:
        require(entry.sources and len({s.language for s in entry.sources}) == len(entry.sources),
                f"Missing or repeated source language for {entry.packageName}")
    return result


def verify_upgrade(previous, current, previous_ref=None):
    old = entries_by_package(previous)
    new = entries_by_package(current)
    require(previous.signingKey == current.signingKey, "Store signing identity changed")
    require(previous.name == current.name and previous.badgeLabel == current.badgeLabel,
            "Store name or badge changed")
    require(old.keys() <= new.keys(), "An existing extension disappeared")
    changed = False
    for package, before in old.items():
        after = new[package]
        by_language = {s.language: s.id for s in after.sources}
        for source in before.sources:
            require(by_language.get(source.language) == source.id,
                    f"Source ID changed or disappeared for {package} {source.language}")
        require(after.versionCode >= before.versionCode, f"Version downgrade for {package}")
        if after.versionCode == before.versionCode:
            require(before == after, f"Metadata changed without a version bump for {package}")
            if previous_ref:
                for url in (before.resources.jarUrl, before.resources.apkUrl):
                    name = url.rsplit("/", 1)[-1]
                    path = Path(name.rsplit(".", 1)[-1]) / name
                    data = subprocess.check_output(["git", "show", f"{previous_ref}:{path.as_posix()}"])
                    require(path.read_bytes() == data, f"Replaced an existing release at {path}")
            print(f"Unchanged {after.name} {after.versionName}")
        else:
            require(after.versionName != before.versionName, f"Version name did not change for {package}")
            changed = True
            print(f"Upgrade {after.name} {before.versionName} -> {after.versionName}")
    for package in sorted(new.keys() - old.keys()):
        changed = True
        print(f"Added {new[package].name} {new[package].versionName}")
    require(changed, "The selected previous revision already has these versions")


def verify_indexes(schema):
    index = schema.Index.FromString(gzip.decompress(Path("index.pb").read_bytes()))
    mirror = json_format.Parse(Path("index.json").read_text(encoding="utf-8"), schema.Index())
    require(index == mirror, "ProtoJSON and protobuf differ")
    repo = json.loads(Path("repo.json").read_bytes())["meta"]
    require(index.signingKey == repo["signingKeyFingerprint"], "Repository signing keys differ")
    require((index.name, index.badgeLabel, index.contact.website) == (repo["name"], "MF", repo["website"]),
            "Wrong repository identity")
    require(index.iconUrl == f"{BASE}/art/mangafire-web.png", "Wrong store icon")
    entries = entries_by_package(index)
    legacy = json.loads(Path("index.min.json").read_bytes())
    require(legacy == json.loads(Path("index.tachimanga.json").read_bytes()), "Legacy indexes differ")
    require([e["pkg"] for e in legacy] == list(entries), "Legacy package list differs or has duplicates")
    expected = {p.package: p for p in packages()}
    require(entries.keys() == expected.keys(), "The store does not match the source catalog")
    for listing in legacy:
        entry = entries[listing["pkg"]]
        pkg = expected[entry.packageName]
        require(listing == pkg.listing(), f"Wrong legacy entry for {pkg.name}")
        require((entry.name, entry.versionCode, entry.versionName) == (pkg.name, pkg.code, pkg.version),
                f"Wrong name or version for {pkg.name}")
        require(entry.contentWarning == schema.CONTENT_WARNING_MIXED and entry.extensionLib == "1.6",
                f"Unexpected content warning or extension library for {pkg.name}")
        sources = {(s.language, s.id, s.name, s.homeUrl) for s in entry.sources}
        advertised = {(s["lang"], int(s["id"]), s["name"], s["baseUrl"]) for s in listing["sources"]}
        require(sources == advertised, f"Source name, host, language or ID mismatch for {pkg.name}")
        require(entry.resources.DESCRIPTOR.fields_by_name["jarUrl"].number == 501, "Wrong JAR field")
        require(entry.resources.iconUrl == f"{BASE}/{pkg.icon.as_posix()}", f"Wrong icon URL for {pkg.name}")
        require((Path("icon") / (pkg.package + ".png")).read_bytes() == pkg.icon.read_bytes(),
                f"Stale icon for {pkg.name}")
    return index


def verify_packages(index, cache):
    entries = entries_by_package(index)
    downloads = {}
    java = cache / "jdk/bin/java.exe"
    signer = cache / "tools/lib/apksigner.jar"
    for pkg in packages():
        entry = entries[pkg.package]
        validate_build(pkg)
        release = f"{RELEASES}/{pkg.tag}"
        downloads.setdefault(f"{release}/SHA256SUMS.txt", set()).update(checksum_lines(pkg))
        for kind, url in (("jar", entry.resources.jarUrl), ("apk", entry.resources.apkUrl)):
            name = f"{pkg.stem}.{kind}"
            require(url == f"{release}/{name}", f"Wrong release URL for {name}")
            file = pkg.file(kind)
            with zipfile.ZipFile(file) as archive:
                names = archive.namelist()
                require(len(set(names)) == len(names) and archive.testzip() is None, f"Bad ZIP structure in {name}")
                manifest = archive.read("AndroidManifest.xml")
                if kind == "jar":
                    require(names[0] == "AndroidManifest.xml" and manifest.startswith(b"<?xml"),
                            "JAR must start with the text Android manifest")
                    root = ET.fromstring(manifest)
                    require((root.get("package"), root.get(ANDROID + "versionName"), root.get(ANDROID + "versionCode")) ==
                            (entry.packageName, entry.versionName, str(entry.versionCode)), "JAR identity differs from index")
                    factory = next(item.get(ANDROID + "value") for item in root.findall("application/meta-data")
                                   if item.get(ANDROID + "name") == "tachiyomi.extension.class")
                    require(factory.replace(".", "/") + ".class" in names and "classes.dex" not in names,
                            f"Missing JVM factory in {name}")
                else:
                    require(manifest.startswith(b"\x03\x00\x08\x00") and "classes.dex" in names, "Invalid APK layout")
                    badging = subprocess.check_output([cache / "tools/aapt2.exe", "dump", "badging", file], encoding="utf-8")
                    expected = (f"package: name='{entry.packageName}' versionCode='{entry.versionCode}' "
                                f"versionName='{entry.versionName}'")
                    require(badging.startswith(expected), "APK identity differs from index")
            # A JAR has a plain manifest and needs an explicit SDK for apksigner.
            options = ["--min-sdk-version", "21"] if kind == "jar" else []
            report = subprocess.check_output([java, "-jar", signer, "verify", "--print-certs", *options, file], text=True)
            signers = [line.split(": ")[-1] for line in report.splitlines() if "certificate SHA-256 digest:" in line]
            require(signers == [index.signingKey], f"Wrong signer for {name}")
            downloads[url] = file
    return downloads


def public_urls(index):
    urls = {index.iconUrl: Path("art/mangafire-web.png")}
    for branch in BRANCHES:
        raw = f"https://raw.githubusercontent.com/{REPOSITORY}/{branch}"
        urls[f"https://github.com/{REPOSITORY}/raw/{branch}/index.pb"] = Path("index.pb")
        for path in ("index.pb", "index.json", "index.min.json", "index.tachimanga.json", "repo.json"):
            urls[f"{raw}/{path}"] = Path(path)
        for pkg in packages():
            urls[f"{BASE}/{pkg.icon.as_posix()}"] = pkg.icon
            urls[f"{raw}/icon/{pkg.package}.png"] = pkg.icon
            for kind in ("apk", "jar"):
                name = f"{pkg.stem}.{kind}"
                urls[f"{raw}/{kind}/{name}"] = pkg.file(kind)
    urls[f"https://raw.githubusercontent.com/{REPOSITORY}/refs/heads/master/index.min.json"] = Path("index.min.json")
    return urls


def github(path):
    url = f"https://api.github.com/repos/{REPOSITORY}"
    try:
        with urllib.request.urlopen(f"{url}/{path}" if path else url, timeout=30) as response:
            return json.load(response)
    except OSError as exc:
        raise ValueError(f"Could not read the public GitHub listing for {path or REPOSITORY} ({exc})") from exc


def github_list(path):
    page = 1
    while True:
        items = github(f"{path}?per_page=100&page={page}")
        yield from items
        if len(items) < 100:
            return
        page += 1


def verify_inventory(catalog):
    """Audit the public Code, Releases and Tags pages without changing GitHub."""
    require(github("")["default_branch"] in BRANCHES, "GitHub opens a branch outside the public store")
    revisions = set()
    for branch in BRANCHES:
        tree = github(f"git/trees/{branch}?recursive=1")
        require(not tree["truncated"], f"Incomplete GitHub listing for {branch}")
        revisions.add(tree["sha"])
        paths = (item["path"] for item in tree["tree"] if item["type"] == "blob")
        check_package_paths(paths, catalog, f"GitHub branch {branch}")
    require(len(revisions) == 1, "The public store branches differ")

    # A partial update still needs the old group for unchanged extensions.
    # Report only fully superseded groups and the old per-extension tags.
    active = {pkg.tag for pkg in catalog}
    slugs = "|".join(re.escape(pkg.slug) for pkg in catalog)
    legacy_tag = re.compile(rf"(?:(?:{slugs})-)?v1\.6\.\d+")
    releases = {row["tag_name"]: row for row in github_list("releases")}
    tags = {row["name"] for row in github_list("tags")}
    for label, names in (("releases", releases.keys()), ("tags", tags)):
        missing = active - names
        require(not missing, f"Missing GitHub {label}: {sorted(missing)}")
        obsolete = sorted(tag for tag in names - active if STORE_TAG.fullmatch(tag) or legacy_tag.fullmatch(tag))
        require(not obsolete, f"Superseded GitHub {label}: {obsolete}")
    for pkg in catalog:
        assets = {item["name"]: item for item in releases[pkg.tag]["assets"] if item["state"] == "uploaded"}
        require("SHA256SUMS.txt" in assets, f"Missing checksums on {pkg.tag}")
        expected = {pkg.file(kind).name for kind in FORMATS}
        extra = [name for name in assets.keys() - expected if name.startswith(f"tachiyomi-{pkg.language}.{pkg.slug}-v")
                 and name.endswith((".apk", ".jar"))]
        require(not extra, f"Multiple versions of {pkg.name} on {pkg.tag}: {extra}")
        for kind in FORMATS:
            name = pkg.file(kind).name
            require(name in assets, f"Missing release asset {name}")
            require(assets[name].get("digest") == f"sha256:{pkg.digests[kind]}", f"Wrong GitHub digest for {name}")
    print(f"Verified {len(BRANCHES)} public branches. Active releases and tags: {', '.join(sorted(active))}.")


def check_download(pair):
    url, file = pair
    try:
        with urllib.request.urlopen(url, timeout=30) as response:
            require(response.status == 200 and response.url.startswith("https://"), f"Failed to fetch {url}")
            data = response.read()
    except OSError as exc:
        raise ValueError(f"Failed to fetch {url} ({exc})") from exc
    if isinstance(file, set):
        # Older grouped releases can still serve one unchanged extension.
        # Validate its two files without requiring all other versions to be current.
        lines = data.decode("ascii").splitlines()
        names = {line[66:] for line in lines}
        require(all(re.fullmatch(r"[a-f0-9]{64}  [\w.-]+\.(?:jar|apk)", line) for line in lines)
                and len(names) == len(lines) and file.issubset(lines), f"Incorrect release checksums at {url}")
        return
    local = file.read_bytes()
    if file.suffix == ".json":
        require(json.loads(data) == json.loads(local), f"Stale JSON at {url}")
    else:
        require(data == local, f"Stale or incorrect bytes at {url}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--previous", help="Previous release tag or commit to compare against")
    parser.add_argument("--cache", type=Path, default=default_cache(ROOT),
                        help="Directory prepared by build.ps1 (default: build/tool-cache).")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--assets", action="store_true", help="Check public release assets before pushing the indexes")
    mode.add_argument("--online", action="store_true", help="Check assets and all published branches")
    mode.add_argument("--inventory", action="store_true",
                      help="Run online checks and audit public files, releases and tags after cleanup")
    args = parser.parse_args()
    os.chdir(ROOT)
    if (ROOT / ".git").exists():
        check_package_paths(tracked_files(), packages(), "Git index")
    schema = load_schema()
    index = verify_indexes(schema)
    if args.previous:
        old = subprocess.check_output(["git", "show", f"{args.previous}:index.pb"])
        verify_upgrade(schema.Index.FromString(gzip.decompress(old)), index, args.previous)
    downloads = verify_packages(index, args.cache)
    print(f"Verified both package formats for {len(index.extensionList.extensions)} extensions and all local indexes.")
    if args.online or args.inventory:
        downloads.update(public_urls(index))
    if args.online or args.inventory or args.assets:
        failed = []
        with ThreadPoolExecutor(max_workers=5) as pool:
            checks = [pool.submit(check_download, item) for item in downloads.items()]
            for check in checks:
                try:
                    check.result()
                except ValueError as exc:
                    failed.append(str(exc))
        if failed:
            raise SystemExit(f"{len(failed)} of {len(downloads)} public checks failed\n" + "\n".join(failed))
        print(f"Verified {len(downloads)} public downloads.")
    if args.inventory:
        verify_inventory(packages())


if __name__ == "__main__":
    main()
