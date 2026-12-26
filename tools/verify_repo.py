"""Verify an update before switching branches and again through the public store."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import gzip
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

from google.protobuf import json_format

from update_repo import ANDROID, BASE, RELEASES, REPOSITORY, ROOT, load_schema


def require(condition, message):
    if not condition:
        raise ValueError(message)


def verify_upgrade(previous, current):
    old, = previous.extensionList.extensions
    new, = current.extensionList.extensions
    require(previous.signingKey == current.signingKey, "Store signing identity changed")
    require(old.packageName == new.packageName, "Extension package changed")
    require(new.versionCode > old.versionCode and new.versionName != old.versionName,
            f"No new version after {old.versionName} ({old.versionCode})")
    by_language = {s.language: s.id for s in new.sources}
    for source in old.sources:
        require(by_language.get(source.language) == source.id,
                f"Source ID changed or disappeared for {source.language}")
    print(f"Upgrade {old.versionName} ({old.versionCode}) -> {new.versionName} ({new.versionCode})")


def verify_indexes(schema):
    index = schema.Index.FromString(gzip.decompress(Path("index.pb").read_bytes()))
    mirror = json_format.Parse(Path("index.json").read_text(encoding="utf-8"), schema.Index())
    require(index == mirror, "ProtoJSON and protobuf differ")
    entry, = index.extensionList.extensions
    legacy, = json.loads(Path("index.min.json").read_bytes())
    require([legacy] == json.loads(Path("index.tachimanga.json").read_bytes()), "Legacy indexes differ")
    require((legacy["pkg"], legacy["code"], legacy["version"]) ==
            (entry.packageName, entry.versionCode, entry.versionName), "Legacy package or version differs")
    require(legacy["lang"] == "all" and legacy["nsfw"] == 1 and
            entry.contentWarning == schema.CONTENT_WARNING_MIXED, "Expected mixed, multilingual catalog")
    sources = {(s.language, s.id, s.name, s.homeUrl) for s in entry.sources}
    advertised = {(s["lang"], int(s["id"]), s["name"], s["baseUrl"]) for s in legacy["sources"]}
    require(sources == advertised and len(entry.sources) == len(legacy["sources"]) == 7
            and len({s.id for s in entry.sources}) == len({s.language for s in entry.sources}) == 7,
            "Language or source ID mismatch")
    fingerprint = json.loads(Path("repo.json").read_bytes())["meta"]["signingKeyFingerprint"]
    require(index.signingKey == fingerprint, "Repository signing keys differ")
    require(entry.extensionLib == "1.6" and entry.versionName.startswith("1.6.")
            and entry.versionCode == 106000 + int(entry.versionName.split(".")[-1]), "Invalid release version")
    require(entry.resources.DESCRIPTOR.fields_by_name["jarUrl"].number == 501, "Wrong JAR field")
    require(legacy["apk"] == f"tachiyomi-all.mangafireweb-v{entry.versionName}.apk", "Wrong APK name")
    return index


def verify_packages(index, cache):
    entry, = index.extensionList.extensions
    checksums = Path("dist/SHA256SUMS.txt").read_text(encoding="ascii").splitlines()
    release = f"{RELEASES}/v{entry.versionName}"
    downloads = {f"{release}/SHA256SUMS.txt": Path("dist/SHA256SUMS.txt")}
    java = cache / "jdk/bin/java.exe"
    signer = cache / "tools/lib/apksigner.jar"
    for kind, url in (("jar", entry.resources.jarUrl), ("apk", entry.resources.apkUrl)):
        name = f"tachiyomi-all.mangafireweb-v{entry.versionName}.{kind}"
        require(url == f"{release}/{name}", f"Wrong release URL for {name}")
        file = Path("dist") / name
        data = file.read_bytes()
        require(f"{hashlib.sha256(data).hexdigest()}  {name}" in checksums, f"Bad checksum for {name}")
        require(Path(name).read_bytes() == data == (Path(kind) / name).read_bytes(), f"Stale copy of {name}")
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
    entry, = index.extensionList.extensions
    icon = Path("art/mangafire-web.png")
    require(index.iconUrl == entry.resources.iconUrl == f"{BASE}/{icon.as_posix()}", "Wrong artwork URL")
    urls = {index.iconUrl: icon}
    for branch in ("master", "repo", "legacy"):
        raw = f"https://raw.githubusercontent.com/{REPOSITORY}/{branch}"
        urls[f"https://github.com/{REPOSITORY}/raw/{branch}/index.pb"] = Path("index.pb")
        for path in ("index.pb", "index.json", "index.min.json"):
            urls[f"{raw}/{path}"] = Path(path)
        urls[f"{raw}/icon/{entry.packageName}.png"] = icon
        for kind in ("apk", "jar"):
            name = f"tachiyomi-all.mangafireweb-v{entry.versionName}.{kind}"
            urls[f"{raw}/{kind}/{name}"] = Path("dist") / name
    urls[f"https://raw.githubusercontent.com/{REPOSITORY}/refs/heads/master/index.min.json"] = Path("index.min.json")
    return urls


def check_download(pair):
    url, file = pair
    with urllib.request.urlopen(url, timeout=30) as response:
        require(response.status == 200 and response.url.startswith("https://"), f"Failed to fetch {url}")
        data = response.read()
    local = file.read_bytes()
    if file.suffix == ".json":
        require(json.loads(data) == json.loads(local), f"Stale JSON at {url}")
    elif file.suffix == ".txt":
        require(data.splitlines() == local.splitlines(), f"Wrong checksums at {url}")
    else:
        require(data == local, f"Stale or incorrect bytes at {url}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--previous", help="Previous release tag or commit to compare against")
    parser.add_argument("--cache", type=Path, default=Path(tempfile.gettempdir()) / "tachimanga-mf-build")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--assets", action="store_true", help="Check public release assets before pushing the indexes")
    mode.add_argument("--online", action="store_true", help="Check assets and all published branches")
    args = parser.parse_args()
    os.chdir(ROOT)
    schema = load_schema()
    index = verify_indexes(schema)
    if args.previous:
        old = subprocess.check_output(["git", "show", f"{args.previous}:index.pb"])
        verify_upgrade(schema.Index.FromString(gzip.decompress(old)), index)
    downloads = verify_packages(index, args.cache)
    print("Both signed packages and all local indexes agree.")
    if args.online:
        downloads.update(public_urls(index))
    if args.online or args.assets:
        with ThreadPoolExecutor(max_workers=5) as pool:
            list(pool.map(check_download, downloads.items()))
        print(f"Verified {len(downloads)} public downloads.")


if __name__ == "__main__":
    main()
