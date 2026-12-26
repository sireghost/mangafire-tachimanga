"""Refresh both Tachimanga indexes and package paths after a signed build."""
import gzip
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import urllib.request
import xml.etree.ElementTree as ET
import zipfile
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


def main():
    os.chdir(ROOT)
    schema = load_schema()
    manifest = ET.parse("AndroidManifest.xml").getroot()
    version = manifest.attrib[ANDROID + "versionName"]
    code = int(manifest.attrib[ANDROID + "versionCode"])
    package = manifest.attrib["package"]
    meta = {item.attrib[ANDROID + "name"]: item.attrib[ANDROID + "value"]
            for item in manifest.findall("application/meta-data")}
    listing, = json.loads(Path("index.min.json").read_text(encoding="utf-8"))
    repo = json.loads(Path("repo.json").read_text(encoding="utf-8"))["meta"]
    if listing["pkg"] != package or code < listing["code"]:
        raise ValueError("Unexpected package change or version downgrade")
    name = meta["tachiyomix.name"]
    base = f"tachiyomi-all.mangafireweb-v{version}"
    apk, jar = base + ".apk", base + ".jar"
    checksums = Path("dist/SHA256SUMS.txt").read_text(encoding="ascii").splitlines()
    for filename in (apk, jar):
        digest = hashlib.sha256((Path("dist") / filename).read_bytes()).hexdigest()
        if f"{digest}  {filename}" not in checksums:
            raise ValueError(f"{filename} is missing from this build's checksums")
    with zipfile.ZipFile(Path("dist") / jar) as archive:
        if archive.read("AndroidManifest.xml") != Path("AndroidManifest.xml").read_bytes():
            raise ValueError("Rebuild the signed JAR with the current XML manifest")

    listing.update(apk=apk, version=version, code=code, nsfw=int(meta["tachiyomi.extension.nsfw"]))
    icon = BASE + "/art/mangafire-web.png"
    index = schema.Index(name=name, badgeLabel="MF", signingKey=repo["signingKeyFingerprint"], iconUrl=icon)
    index.contact.website = repo["website"]
    extension = index.extensionList.extensions.add(
        name=name, packageName=package, versionCode=code, versionName=version,
        extensionLib=meta["tachiyomix.extensionLib"],
        contentWarning={"0": schema.CONTENT_WARNING_SAFE, "1": schema.CONTENT_WARNING_MIXED,
                        "2": schema.CONTENT_WARNING_NSFW}[meta["tachiyomix.contentWarning"]],
    )
    # Store clients follow these URLs. Legacy clients construct paths from
    # index.min.json and still need the copies in apk/ and jar/.
    extension.resources.apkUrl = f"{RELEASES}/v{version}/{apk}"
    extension.resources.jarUrl = f"{RELEASES}/v{version}/{jar}"
    extension.resources.iconUrl = icon
    for src in listing["sources"]:
        extension.sources.add(id=int(src["id"]), name=src["name"], language=src["lang"], homeUrl=src["baseUrl"])

    for folder, filename in (("apk", apk), ("jar", jar)):
        Path(folder).mkdir(exist_ok=True)
        shutil.copyfile(Path("dist") / filename, Path(folder) / filename)
        shutil.copyfile(Path("dist") / filename, filename)
    Path("icon").mkdir(exist_ok=True)
    shutil.copyfile("art/mangafire-web.png", f"icon/{package}.png")
    encoded = json.dumps([listing], separators=(",", ":")).encode("utf-8")
    for alias in ("index.min.json", "index.tachimanga.json"):
        Path(alias).write_bytes(encoded)
    # Keep index.json a proper ProtoJSON mirror, including string-encoded
    # 64-bit source IDs. Only the two legacy aliases use the flat list.
    modern = json_format.MessageToJson(index, preserving_proto_field_name=True)
    Path("index.json").write_bytes(modern.encode("utf-8"))
    Path("index.pb").write_bytes(gzip.compress(index.SerializeToString(deterministic=True), mtime=0))
    print(f"Prepared {name} {version} ({code}) with {len(extension.sources)} sources.")


if __name__ == "__main__":
    main()
