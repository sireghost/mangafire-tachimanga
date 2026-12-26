# MangaFire Web for Tachimanga

MangaFire Web is an unofficial source for [MangaFire](https://mangafire.to/). It runs inside Tachimanga on your iPhone or iPad. No PC, extension repository or helper server is needed while you read.

## Install and update

In **Settings → Extensions → Extension repositories** (or **Extension stores**), add this [repository](https://tachimanga.app/help/guides/repositories.html) by URL once. If you already have this store saved, keep the same entry.

<https://github.com/sireghost/mangafire-tachimanga/raw/master/index.pb>

1. In **Browse → Extensions**, refresh the list. Enable **Multi** and allow mixed/18+ sources if needed. The extension includes English and six other languages.
2. Select **MangaFire Web** from this repository. Tap **Add** or **Install** the first time and **Update** for later releases. If the current version is installed, **Installed** is expected. A local APK import may appear as a separate entry. Choose the repository entry once if available.
3. Go to **Browse → Sources** and open **MangaFire Web** under your language. Check the bottom of **Filters** for the running build. A local import can leave the Extensions list showing the original version.
4. Open **Popular** or **Latest**, search for a title, then open a chapter. You can also paste a MangaFire `https://mangafire.to/title/…` link into source search.

If an update is missing, allow several minutes for GitHub caches to refresh and reopen **Browse → Extensions**. Check the version in the extension details and the version at the bottom of the source’s **Filters**. A file import can leave the details label behind. Make a backup before changing installations. Keep your library and existing source entries in place.

For manual installation, save [the signed APK](dist/tachiyomi-all.mangafireweb-v1.6.11.apk) in Files and use **Browse → Extensions → +**. The [repository JAR](dist/tachiyomi-all.mangafireweb-v1.6.11.jar) has a text XML manifest starting in 1.6.9. Older JARs could fail with “Content is not allowed in prolog.”

This package has its own source IDs. Installing it leaves existing MangaFire library entries on their original source. To move those entries, use [Tachimanga’s source migration](https://tachimanga.app/help/guides/source-migration.html) after confirming you can open a chapter.

For bulk migration, put **MangaFire Web** in the correct language first, choose **Use first source with alternative**, and wait for matching to finish. Review the matches and enable the backup before confirming. Tachimanga selects the matches and transfers progress. Downloaded chapters do not transfer.

## Source settings

Open the settings for **MangaFire Web** in the language you use. Each language saves its own choices. If the screen was open during an update, reopen it or tap **Refresh**.

| Setting | Default | Effect |
| --- | --- | --- |
| Content rating | All ratings | Sets the default for Popular, Latest, search and migration. Filters can override it for one search. |
| Prefer volume releases | Off | Keeps chapters with volume labels when present. Series without those labels keep all releases. |
| Merge duplicate chapters | Off | Keeps both releases by default. When on, combines official and unofficial releases of the same numbered chapter. |
| Prefer official chapters | Off | Chooses official releases when merging. When off, unofficial releases take priority. Single releases stay visible either way. |
| Fast chapter refresh | On | Checks the latest releases and reuses a complete, matching history for up to 24 hours. Turn off to check every page. |
| Retry missing titles | On | With All ratings and default filters, looks for an exact 18+ match when the first search page lacks one. |

After changing release settings, refresh the chapter list. Back up your library before hiding releases. Tachimanga can remove progress and download records for chapters that leave the list. Reversing the setting restores available releases on the next refresh.

## What it supports

- English, French, Japanese, Spanish, Latin American Spanish, Portuguese and Brazilian Portuguese, subject to availability on the site.
- Monthly Popular, Latest, title search, direct title or chapter links, content-rating, genre, type, status, year, chapter-count and sort filters. The content-rating filter includes Erotica and Pornographic 18+ choices.
- Cover, synopsis, credits, genres, publication status and chapter dates. Duplicate chapter numbers keep their separate links. Chapters expose `official` and `unofficial` scanlators so Tachimanga can filter them separately.
- Catalog and detail covers use MangaFire’s full 400×600 poster URL through the canonical CDN host, with a cache-busting query so an older 100×150 thumbnail is not reused after upgrading. Manga entries also carry a cover-variant URL so Tachimanga creates a fresh cover record instead of reusing an existing low-resolution cache entry.
- Numbered chapter lists, paged readers and vertical strips. Chapters appear in the order returned by the site. Volume-only listings are not included.

## If something does not load

The extension uses MangaFire’s normal web interface inside Tachimanga's WebView. A long series can take longer on the first visit because the site returns only 20 releases at a time. On later refreshes, the extension checks the latest releases and reuses a complete, matching history for up to 24 hours. An expired or incomplete history gets a full scan.

- If MangaFire returns **403** or **429**, check the same page in the app’s WebView. Complete any normal verification there or try again later. An unavailable page on the website can also be unavailable in the extension.
- If an old page link expires, reopen the chapter so MangaFire can supply fresh image links.
- Loading a chapter can affect MangaFire's own reading history. The extension restores the site's original language selection after collecting a list when that option is available. It does not need your password or an API key.
- Report the title link, affected language, chapter number, app version and exact error if something fails. Keep login cookies and temporary image links private.

## Verification

The tests load the signed JAR against public Tachimanga interfaces, parse the raw JAR manifest and compare simulated chapter and reader loading against 1.6.8. The tests cover all seven source registrations, search options and ordered results. Actual iOS installation, timing and bulk matching depend on the app and device.

## GitHub distribution

The [GitHub repository](https://github.com/sireghost/mangafire-tachimanga) also publishes a [legacy JSON index](https://raw.githubusercontent.com/sireghost/mangafire-tachimanga/legacy/index.min.json) for older clients. Use one index at a time. The primary protobuf index and its ProtoJSON mirror point to the signed APK and JAR in [GitHub Releases](https://github.com/sireghost/mangafire-tachimanga/releases). The `repo` branch supports clients that resolve the GitHub repository by name. Keep the signing identity and source IDs stable between updates.

## Build and test on Windows

Run these commands from the project directory in PowerShell 7.4 or newer. Tests also use Node.js 22 or newer.

```powershell
.\build.ps1
.\test.ps1
```

The build downloads the pinned JDK, Kotlin compiler, Android tools and compile-only dependencies into the temporary build cache and verifies their SHA-256 hashes. The JAR and APK go in `dist` with [SHA-256 checksums](dist/SHA256SUMS.txt). Use `.\build.ps1 -JarOnly` to skip the APK. The self-signed local key and its password stay in the ignored `.signing` folder. Keep them private and back them up if you plan to sign future updates.

The tests compare the compiled JavaScript against [the parser](web/MangaFire.js), inspect the package, run offline DOM fixtures, and load the JAR against [Tachimanga’s published host classes](https://github.com/tachimanga/Tachidesk-Server/tree/2e52214106ffab02d13ff61a620def78414a8a45). Network transport and native WebView callbacks are simulated for the desktop tests. Host code and test dependencies are excluded from both packages.

To prepare a repository update after both packages pass, run `python tools/update_repo.py` with Python 3.10+ and `protobuf>=7.35.1`. The script checks the build outputs and uses the pinned [Keiyoushi schema](https://github.com/keiyoushi/extensions-source/blob/1284757b37c4acacd448faddceb532742bc5dcb9/.github/scripts/index.proto). Publish and verify the signed release assets under the matching `v<version>` tag before updating the `master`, `repo` and `legacy` branches together.

Use the previous release tag to check that the new build is an upgrade. For example, these checks compare 1.6.11 with 1.6.10.

```powershell
# Before uploading anything
python tools/verify_repo.py --previous v1.6.10
# After publishing the APK, JAR and SHA256SUMS.txt on the release
python tools/verify_repo.py --previous v1.6.10 --assets
# After publishing the indexes on all three branches
python tools/verify_repo.py --previous v1.6.10 --online
```

The verifier checks both signing certificates, the package and source IDs, version numbers, archive contents, checksums and feed formats. The online checks download the assets and compare them with the local files. They use the build tools from `build.ps1`. Pass `--cache` if you set a custom build cache.
