# Building and testing the extensions

[Store and installation](../README.md) · [Changelog](../CHANGELOG.md) · [Live checks and optional advice](MAINTENANCE.md)

## Test the current signed files

Use Windows, PowerShell 7.4 or newer and Node.js 22 or newer. Run the commands from the repository root. The first run downloads pinned build tools and test dependencies. Tests use synthetic data and do not access a personal library or contact a manga site.

The default tool cache is `build/tool-cache/` in this checkout. Git ignores it. To share tools between checkouts, use the same absolute path with `-Cache` on both PowerShell scripts and `--cache` on the Python verifier and site checker.

```powershell
.\test.ps1 -Source all
.\test.ps1 -Source comixweb
.\test.ps1 -Source all -LoadCycles 2000
.\test.ps1 -Source all -UpgradeFrom fe731984e252804ae6a28186074894be1d56f45b
```

The tests use the current signed files in `jar/` and `apk/`. They check manifests, source IDs, settings, search, updates and page order against [Tachimanga’s public host interfaces](https://github.com/tachimanga/Tachidesk-Server/tree/2e52214106ffab02d13ff61a620def78414a8a45), including OkHttp 4 and 5. The browser tests execute the scripts embedded in each JAR. The older MangaFire benchmark package is pinned by commit and SHA-256 in [host-tests.json](../tools/host-tests.json).

- `-LoadCycles` runs repeated refreshes with 2,499 releases per source and a 96 MiB heap. Timings cover desktop code with prepared responses.
- `-UpgradeFrom` requires a trusted earlier store commit available locally. The test extracts archived JARs from Git, checks the exact blob IDs and compares saved preferences, chapter links, scanlators and reader pages after upgrading. MangaFire 1.6.8 and 1.6.9 predate the settings screen, so the test checks all seven languages without saving preferences on those versions. Only selected extensions with newer versions are tested.
- For an optional browser check, run the following in a Python virtual environment. `-WebKit` runs the signed extensions’ OkHttp 5 and upgrade tests with a phone-sized WebKit viewport. The last command also checks slow reader navigation at phone and desktop sizes. Playwright serves the test documents and images locally. Installation prompts, actual iOS performance and live website behavior still need device checks.

```powershell
python -m pip install playwright==1.66.1
python -m playwright install webkit
.\test.ps1 -Source all -WebKit -UpgradeFrom fe731984e252804ae6a28186074894be1d56f45b
python tests/webkit_smoke.py
```

## Build locally

```powershell
.\build.ps1 -Source mangafireweb
.\build.ps1 -Source comixweb
.\build.ps1 -Source mangadistrictweb
.\build.ps1 -Source mangadistrictmergeweb
.\build.ps1 -Source toongodweb
```

Omitting `-Source` builds MangaFire. Each build writes a JAR, APK and SHA-256 checksums to the ignored `dist/` directory. Use `-JarOnly` for local development and run a complete build before preparing an update. Local builds leave the published copies untouched. The test runner prefers the signed store copy for an existing version.

The build checks pinned tool downloads. A fresh checkout creates a new signing identity on its first signed build. Only the original store key can sign compatible updates. Keep the key and password in the ignored `.signing/` folder private and backed up.

## Prepare a store update

1. Save the last published commit in `$previous`. Increment only changed versions in [AndroidManifest.xml](../AndroidManifest.xml) or [sources/catalog.json](../sources/catalog.json). Preserve package names, source IDs and signing identity.
2. Build the changed extensions with the store key. Choose an unused tag such as `store-YYYY.MM.DD` or `store-YYYY.MM.DD-2` for a second update on the same day. Use Python 3.10+ and `protobuf>=7.35.1`. The generator checks the pinned [Keiyoushi schema](https://github.com/keiyoushi/extensions-source/blob/1284757b37c4acacd448faddceb532742bc5dcb9/.github/scripts/index.proto).

```powershell
$previous = git rev-parse origin/master
$tag = 'store-' + (Get-Date -Format yyyy.MM.dd)
python tools/update_repo.py --release $tag --stage
python tools/update_repo.py --check
python -m unittest discover -s tests -p test_store.py
.\test.ps1 -Source all -UpgradeFrom $previous
python tools/verify_repo.py --previous $previous
```

3. Review the staged files, update the guides and changelog, then commit the code and store files together. The generator keeps one current APK and JAR per extension for older clients. It removes obsolete package paths from Git’s index while leaving local copies in place. Unchanged versions keep the release URLs and hashes recorded in [sources/releases.json](../sources/releases.json).
4. Create an annotated tag at the reviewed commit. Push only that tag with `git push --no-follow-tags origin "refs/tags/$tag"`. Publish **one GitHub Release** with both signed formats for each changed source and `build/<tag>/SHA256SUMS.txt`. Verify every download before updating the stores.

```powershell
python tools/verify_repo.py --previous $previous --assets &&
    git push --atomic --no-follow-tags origin HEAD:master HEAD:repo HEAD:legacy &&
    python tools/verify_repo.py --previous $previous --online
```

The verifier checks certificates, package contents, unchanged builds, version increments, source IDs, store indexes and the exact installation URL. Use `--cache` for a custom build cache.

## Keep GitHub downloads current

The public branches should contain one APK in `apk/` and one JAR in `jar/` per extension. Both `--stage` and `--check` inspect the Git index. Local build outputs and archived copies can stay on disk.

After the public indexes refresh, compare the tags in [sources/releases.json](../sources/releases.json) with GitHub Releases. A partial update can leave several groups in use. Keep the entire release and its tag while **any** extension still uses it. Back up the assets, release notes and tag before retiring a fully superseded release and its tag. Avoid pushing all local tags, which would restore old versions on GitHub.

Run `python tools/verify_repo.py --inventory` after cleanup. This read-only check repeats the download tests and inspects the GitHub file lists, releases, tags and asset hashes. It reports obsolete downloads and makes no changes.

The [protobuf store](../index.pb) and [ProtoJSON mirror](../index.json) link to signed GitHub Release assets. Older clients use [legacy JSON](../index.min.json) with the `apk/`, `jar/` and `icon/` paths. The `repo` and `legacy` branches stay in sync with `master`.
