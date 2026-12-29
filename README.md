# Tachimanga extensions

Five unofficial extensions for iPhone and iPad, with one shared store and individual **Update** buttons.

## Install or update

**Already have the store?** Open **Browse → Extensions**, pull down to refresh and tap **Update** beside each extension you use. Keep the existing store and installed copies. A normal library refresh checks for new chapters.

**First time?** In **Settings → Extensions → Extension repositories** (or **Extension stores**), choose **Add by URL** and paste this address.

```text
https://github.com/sireghost/mangafire-tachimanga/raw/master/index.pb
```

Open **Browse → Extensions**, enable **English** and **Multi**, then pull down to refresh. Choose **Install** or **Add**. The store appears as **MangaFire Web** with the **MF** badge. These sites carry mixed content, so an active content filter can hide them.

## Choose a source

| Extension and guide | Version | Language filter | What it offers |
| --- | --- | --- | --- |
| [MangaFire Web](src/README.md) | 1.6.20 | Multi | Seven languages, detailed search filters and separate official and unofficial releases |
| [Comix Web](sources/comixweb/README.md) | 1.6.12 | English | Three domains, group filters and saved links across domain changes |
| [MangaDistrict Web](sources/mangadistrictweb/README.md) | 1.6.25 | English | A separate listing for every edition |
| [MangaDistrict Merge](sources/mangadistrictmergeweb/README.md) | 1.6.11 | English | One chapter list for matching editions, with a choice under **Scanlators** |
| [ToonGod Web](sources/toongodweb/README.md) | 1.6.12 | English | Alternative title search, cover size controls and checks for missing pages |

MangaDistrict Web and Merge can stay installed together. Merge checks the exact title and author, plus the artist when available. It keeps original chapter links so you can choose between editions.

## Common questions

- **No update showing?** Check the installed version against the table. GitHub can take several minutes to refresh. Reopen **Browse → Extensions** and check the language filters before changing the store.
- **Moving a library?** Back up first. Follow [Tachimanga’s migration guide](https://tachimanga.app/help/guides/source-migration.html), put your preferred source and language first and review matches. For a full-catalog search, use **All ratings**. Downloads do not transfer.
- **Refresh says the chapter lists differ?** At least 20% of the saved releases for an edition were missing and a second check gave conflicting results. This can happen even when new releases keep the count the same. Check the listing in WebView and try again later. A confirmed removal on the website can still remove a chapter from your library.
- **Hiding duplicate chapters?** Comix and MangaFire keep distinct releases by default. Back up before enabling duplicate merging. Hidden releases can lose progress or download records when Tachimanga refreshes.
- **Blurry cover?** If the source offers **Full-size covers**, enable it and refresh the title. The website’s available images and Tachimanga’s cache limit the visible resolution.
- **Cover missing or out of date?** Refresh the title details online. If a site omits the poster, the extension can keep the previous cover link. A cached image might take longer to change.
- **A chapter ends early?** Update the extension, then reopen the chapter online to request a fresh page list. Updating the extension does not replace a chapter you already downloaded.

[Release downloads](https://github.com/sireghost/mangafire-tachimanga/releases) · [Changelog](CHANGELOG.md) · [Site checks](docs/MAINTENANCE.md) · [Build and test](docs/DEVELOPMENT.md) · [Tachimanga store help](https://tachimanga.app/help/guides/repositories.html)
