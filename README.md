# MangaFire Web for Tachimanga

MangaFire Web is an unofficial source for [MangaFire](https://mangafire.to/). It runs inside Tachimanga on your iPhone or iPad. No PC, extension repository or helper server is needed while you read.

## Install

1. Copy [the signed APK](dist/tachiyomi-all.mangafireweb-v1.6.8.apk) to the **Files** app on your device. Keep the `.apk` extension. Current Tachimanga releases import the Android APK package.
2. In an up-to-date Tachimanga, go to **Browse → Extensions → +**. Select the APK from Files. Review any prompt about trusting a locally signed extension.
3. Go to **Browse → Sources** and open **MangaFire Web** under your preferred language. If it is hidden, enable that language in the source list.
4. Open **Popular** or **Latest**, search for a title, then open a chapter. You can also paste a MangaFire `https://mangafire.to/title/…` link into source search.

If your Tachimanga build explicitly documents JAR imports, you can try [the JAR](dist/tachiyomi-all.mangafireweb-v1.6.8.jar). On current iOS releases, a JAR may produce `content is not allowed in prolog` during import because the app expects the APK package. Follow [Tachimanga’s official import instructions](https://tachimanga.app/help/guides/extensions.html) if the app layout changes.

This package has its own source IDs. Installing it leaves existing MangaFire library entries on their original source. To move those entries, use [Tachimanga’s source migration](https://tachimanga.app/help/guides/source-migration.html) after confirming you can open a chapter.

## What it supports

- English, French, Japanese, Spanish, Latin American Spanish, Portuguese and Brazilian Portuguese, subject to availability on the site.
- Monthly Popular, Latest, title search, direct title or chapter links, content-rating, genre, type, status, year, chapter-count and sort filters. The content-rating filter includes Erotica and Pornographic 18+ choices.
- Cover, synopsis, credits, genres, publication status and chapter dates. Duplicate chapter numbers keep their separate links. Chapters expose `official` and `unofficial` scanlators so Tachimanga can filter them separately.
- Catalog and detail covers use MangaFire’s full 400×600 poster URL through the canonical CDN host, with a cache-busting query so an older 100×150 thumbnail is not reused after upgrading. Manga entries also carry a cover-variant URL so Tachimanga creates a fresh cover record instead of reusing an existing low-resolution cache entry.
- Numbered chapter lists, paged readers and vertical strips. Chapters appear in the order returned by the site. Volume-only listings are not included.

## If something does not load

The extension uses MangaFire’s normal web interface inside Tachimanga's WebView. A long series can take longer on the first visit because the site returns only 20 releases at a time. When the app provides existing chapters during a routine update, the extension can reuse the matching older entries.

- If MangaFire returns **403** or **429**, check the same page in the app’s WebView. Complete any normal verification there or try again later. An unavailable page on the website can also be unavailable in the extension.
- If an old page link expires, reopen the chapter so MangaFire can supply fresh image links.
- Loading a chapter can affect MangaFire's own reading history. The extension restores the site's original language selection after collecting a list when that option is available. It does not need your password or an API key.
- Report the title link, affected language, chapter number, app version and exact error if something fails. Keep login cookies and temporary image links private.

## Verification

The signed JAR was loaded against the public Tachimanga host interfaces and models in a desktop test harness. The parser embedded in the build was tested on live MangaFire pages, including English and Latin American Spanish chapter lists, a 20-page manga chapter and a 97-image vertical chapter. The other language sources were checked for registration. Actual iOS installation and reading still require a device test.

## GitHub distribution

The `dist` folder contains the signed APK and JAR for each built version. A GitHub release can host the APK for convenient online download. Keep the `.signing` folder private because future updates must use the same signing identity. Tachimanga builds may still require importing each downloaded APK through its Extensions screen, depending on whether that build supports a custom extension repository.

This repository includes Tachimanga's compressed `index.pb` and JSON `index.min.json` extension repository formats. Add either raw GitHub URL to Tachimanga's extension repositories. Future APK versions can then be discovered from the repository instead of being copied through USB.

Published repository  
<https://github.com/sireghost/mangafire-tachimanga>

Tachimanga repository URL  
<https://raw.githubusercontent.com/sireghost/mangafire-tachimanga/master/index.pb>

For Tachimanga builds that show an empty list for protobuf repositories, use the legacy JSON index below. It is the compatibility format used by several Tachimanga repositories.

Recommended Tachimanga URL  
<https://raw.githubusercontent.com/sireghost/mangafire-tachimanga/refs/heads/master/index.min.json>

JSON fallback URL  
<https://raw.githubusercontent.com/sireghost/mangafire-tachimanga/master/index.min.json>

## Build and test on Windows

Run these commands from the project directory in PowerShell 7.4 or newer. Tests also use Node.js 22 or newer.

```powershell
.\build.ps1
.\test.ps1
```

The build downloads the pinned JDK, Kotlin compiler, Android tools and compile-only dependencies into the temporary build cache and verifies their SHA-256 hashes. The JAR and APK go in `dist` with [SHA-256 checksums](dist/SHA256SUMS.txt). Use `.\build.ps1 -JarOnly` to skip the APK. The self-signed local key and its password stay in the ignored `.signing` folder. Keep them private and back them up if you plan to sign future updates.

The tests compare the compiled JavaScript against [the parser](web/MangaFire.js), inspect the package, run offline DOM fixtures, and load the JAR against [Tachimanga’s published host classes](https://github.com/tachimanga/Tachidesk-Server/tree/2e52214106ffab02d13ff61a620def78414a8a45). Network transport and native WebView callbacks are simulated for the desktop tests. Host code and test dependencies are excluded from both packages.
