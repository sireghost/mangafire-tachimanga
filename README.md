# Tachimanga extensions

Install any of these five unofficial extensions from one store on iPhone or iPad. Each has its own update button and settings. The existing store keeps the name **MangaFire Web** and the **MF** badge.

| Extension and guide | Version | Language filter | Highlights |
| --- | --- | --- | --- |
| [Comix Web](sources/comixweb/README.md) | [1.6.5](https://github.com/sireghost/mangafire-tachimanga/releases/tag/comixweb-v1.6.5) | English | Three domains, genre and tag exclusions, release groups, optional merging and duplicate-card cover selection |
| [MangaDistrict Web](sources/mangadistrictweb/README.md) | [1.6.18](https://github.com/sireghost/mangafire-tachimanga/releases/tag/mangadistrictweb-v1.6.18) | English | Separate official, uncensored and fan series, adjustable cover quality, high-resolution srcset covers, duplicate-card cover selection, volume-qualified chapter links, direct loading and optional WebView |
| [MangaDistrict Merge](sources/mangadistrictmergeweb/README.md) | [1.6.4](https://github.com/sireghost/mangafire-tachimanga/releases/tag/mangadistrictmergeweb-v1.6.4) | English | Conservative edition merging by exact title, author and compatible artist metadata, high-resolution covers, duplicate-card cover selection, with edition and scanlator labels |
| [ToonGod Web](sources/toongodweb/README.md) | [1.6.5](https://github.com/sireghost/mangafire-tachimanga/releases/tag/toongodweb-v1.6.5) | English | Alias matching, genre combinations, full-size covers and duplicate-card cover selection |
| [MangaFire Web](#mangafire-web) | [1.6.13](https://github.com/sireghost/mangafire-tachimanga/releases/tag/v1.6.13) | Multi | Seven languages, merged editions, selectable scanlator labels and refreshed high-resolution cover caching |

## Install and update

If this store is already saved, **keep the existing entry**. Otherwise, go to **Settings → Extensions → Extension repositories** (or **Extension stores**) and [add a repository](https://tachimanga.app/help/guides/repositories.html) by URL.

<https://github.com/sireghost/mangafire-tachimanga/raw/master/index.pb>

1. Open **Browse → Extensions**, enable **English** for the three English extensions and **Multi** for MangaFire. All four sites host mixed content, so a filter that hides mixed or 18+ sources can hide these entries.
2. Pull down to refresh. Choose an extension and tap **Add** or **Install** the first time. Later releases appear as **Update**. If the current version is installed, **Installed** is expected. A manually imported APK or JAR is a separate installation in Tachimanga, so remove that copy and install the repository entry once if you want its future **Update** button.
3. In **Browse → Sources**, open the source in your preferred language. Try **Popular**, **Latest**, a title search or a series link. Check that you can open a chapter.
4. For Comix, choose the domain in source settings. The [Comix hub](https://comix.name/) lists comix.li, comix.st and comix.ws. The extension stores one library entry per series across all three.

A library refresh checks for new chapters. You only need to update the extension when a new extension version is released. Once installed, the sources run in Tachimanga without a PC or a helper server.

If an update is missing, allow several minutes for GitHub caches to refresh and reopen **Browse → Extensions**. A local file import can appear separately or leave an old version label. Keep your library and existing installations in place and back up your library before changing installations.

## Migration and reading progress

Installing a new source leaves existing library entries on their original source. To move them, use [Tachimanga’s source migration](https://tachimanga.app/help/guides/source-migration.html). For bulk migration, put the desired source and language first and choose **Use first source with alternative**. Leave **All ratings** selected in the source settings to search the whole catalog. If the site lists separate editions, check the title, edition and chapter numbers. Review matches and enable the backup before confirming. Tachimanga selects matches and transfers progress. Downloaded chapters do not transfer.

The extensions keep distinct releases by default. Back up your library before enabling chapter merging on Comix or MangaFire. Tachimanga can remove hidden chapters and their progress or download records when it refreshes. Turning merging off restores available chapters after a refresh, but lost records may not return.

## MangaFire Web

[MangaFire](https://mangafire.to/) supports direct title and chapter links in search. To confirm the running build, check the bottom of **Filters**.

For manual installation, save [the signed APK](dist/tachiyomi-all.mangafireweb-v1.6.13.apk) in Files and use **Browse → Extensions → +**. The [repository JAR](dist/tachiyomi-all.mangafireweb-v1.6.13.jar) uses a text XML manifest starting in 1.6.9. Older JARs could fail with “Content is not allowed in prolog.”

### Source settings

Open the settings for **MangaFire Web** in the language you use. Each language saves its own choices. If the screen was open during an update, reopen it or tap **Refresh**.

| Setting | Default | Effect |
| --- | --- | --- |
| Content rating | All ratings | Sets the default for Popular, Latest, search and migration. Filters can override it for one search. |
| Prefer volume releases | Off | Keeps chapters with volume labels when present. Series without those labels keep all releases. |
| Merge duplicate chapters | Off | Keeps both releases by default. When on, combines official and unofficial releases of the same numbered chapter. |
| Merge title variants | Off | Combines matching official, uncensored and alternate editions into one title. Each chapter keeps an edition and scanlator label. |
| Prefer official chapters | Off | Chooses official releases when merging. When off, unofficial releases take priority. Single releases stay visible either way. |
| Fast chapter refresh | On | Checks the latest releases and reuses a complete, matching history for up to 24 hours. Turn off to check every page. |
| Retry missing titles | On | With All ratings and default filters, looks for an exact 18+ match when the first search page lacks one. |

After changing release settings, refresh the chapter list.

### What it supports

- English, French, Japanese, Spanish, Latin American Spanish, Portuguese and Brazilian Portuguese, subject to availability on the site.
- Monthly Popular, Latest, title search, direct title or chapter links, content-rating, genre, type, status, year, chapter-count and sort filters. The content-rating filter includes Erotica and Pornographic 18+ choices.
- Cover, synopsis, credits, genres, publication status and chapter dates. Duplicate chapter numbers keep their separate links. Chapters expose `official` and `unofficial` scanlators so Tachimanga can filter them separately.
- Catalog and detail covers use MangaFire’s full 400×600 poster URL through the canonical CDN host, with a cache-busting query so an older 100×150 thumbnail is not reused after upgrading. Manga entries also carry a cover-variant URL so Tachimanga creates a fresh cover record instead of reusing an existing low-resolution cache entry.
- Numbered chapter lists, paged readers and vertical strips. Chapters appear in the order returned by the site. Volume-only listings are not included.
- When **Merge title variants** is enabled, matching editions share one library title and the scanlator filter can select labels such as `official`, `uncensored` and `official · uncensored`.

### If something does not load

The extension uses MangaFire’s normal web interface inside Tachimanga's WebView. A long series can take longer on the first visit because the site returns only 20 releases at a time. On later refreshes, the extension checks the latest releases and reuses a complete, matching history for up to 24 hours. An expired or incomplete history gets a full scan.

- If MangaFire returns **403** or **429**, check the same page in the app’s WebView. Complete any normal verification there or try again later. An unavailable page on the website can also be unavailable in the extension.
- If an old page link expires, reopen the chapter so MangaFire can supply fresh image links.
- Loading a chapter can affect MangaFire's own reading history. The extension restores the site's original language selection after collecting a list when that option is available. It does not need your password or an API key.
- Report the title link, affected language, chapter number, app version and exact error if something fails. Keep login cookies and temporary image links private.

## Build and test on Windows

Use PowerShell 7.4 or newer and Node.js 22 or newer. The checkout already contains the signed releases. To test them without replacing any packages, run these commands from the project directory.

```powershell
.\test.ps1 -Source all
# To check one source
.\test.ps1 -Source comixweb
```

The tests load signed packages against [Tachimanga’s published host interfaces](https://github.com/tachimanga/Tachidesk-Server/tree/2e52214106ffab02d13ff61a620def78414a8a45). They check the manifests, source IDs, settings, search, chapter updates and page order. The desktop tests simulate HTTP responses and native WebView callbacks. They also run the embedded JavaScript against synthetic pages. The English sources run with both OkHttp 4 and 5. Installation, verification prompts, device performance and migration matching still depend on Tachimanga and iOS.

Build a single source with its key below. Omitting `-Source` builds MangaFire. Building replaces that version’s local files in `dist`. A fresh checkout generates a new signing key, so local builds cannot update the official signed copies in this store.

```powershell
.\build.ps1 -Source comixweb
.\build.ps1 -Source mangadistrictweb
.\build.ps1 -Source toongodweb
.\build.ps1 -Source mangafireweb
```

The build verifies the pinned downloads for the JDK, Kotlin compiler, Android tools and compile-only dependencies. It puts the JAR, APK and SHA-256 checksums in `dist`. Use `-JarOnly` to skip the APK for development. Keep the local key and password in the ignored `.signing` folder private and backed up. Test fixtures, host code and build dependencies stay out of the signed packages.

## Publishing updates

MangaFire uses [AndroidManifest.xml](AndroidManifest.xml) and tags such as `v1.6.13`. Each English extension has its own version and source ID in [sources/catalog.json](sources/catalog.json) and a release tag in the form `<slug>-v<version>`, such as `comixweb-v1.6.1`. Increment only the affected versions. Keep package names, source IDs and the signing identity stable.

The [protobuf index](index.pb) and its [ProtoJSON mirror](index.json) point to the signed APK and JAR in [GitHub Releases](https://github.com/sireghost/mangafire-tachimanga/releases). A [legacy JSON index](https://raw.githubusercontent.com/sireghost/mangafire-tachimanga/legacy/index.min.json) remains available for older clients. Use one index at a time. The `repo` branch supports clients that resolve stores by GitHub name.

Use Python 3.10+ and `protobuf>=7.35.1` for repository checks. The generator verifies the pinned [Keiyoushi schema](https://github.com/keiyoushi/extensions-source/blob/1284757b37c4acacd448faddceb532742bc5dcb9/.github/scripts/index.proto). Set `$previous` to the last published store commit before changing any branches.

```powershell
$previous = git rev-parse origin/master
# After building the changed extensions with the store key
python tools/update_repo.py
python tools/update_repo.py --check
python -m unittest discover -s tests -p test_store.py
.\test.ps1 -Source all
python tools/verify_repo.py --previous $previous
# After publishing each changed extension’s APK, JAR and checksums under its tag
python tools/verify_repo.py --previous $previous --assets
# After pushing the same commit to master, repo and legacy
python tools/verify_repo.py --previous $previous --online
```

The verifier checks signing certificates, package and source IDs, versions, archive contents, checksums and feed formats. It compares unchanged builds with the previous revision. The online checks compare public downloads with the release files, including the exact store URL. Pass `--cache` if you used a custom build cache.
