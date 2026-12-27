# MangaDistrict Web

Use this source to keep each MangaDistrict edition separate. For a combined chapter list with selectable edition labels, see [MangaDistrict Merge](../mangadistrictmergeweb/README.md).

[Open MangaDistrict](https://mangadistrict.com/) · [Tachimanga repository](https://github.com/sireghost/mangafire-tachimanga/raw/master/index.pb)

In **Browse → Extensions**, enable **English** and allow mixed-content sources. Install **MangaDistrict Web** from this store. The purple icon shows a skyline over an open book. A different Manga District extension can stay installed.

## Finding titles

Use **Popular**, **Latest**, or a title search. You can paste a MangaDistrict series or chapter link into search to open its series. Paste a filtered search or archive link to reuse the site’s genre, status, creator, year, sort and rating selections. Tachimanga starts on the first page. A link without an explicit rating uses the saved default. A search for a title in another language may work when the website lists that title as an alternative name.

**Filters** offers content rating, sort order, genre combinations, status, author, artist and release year. Choose **Any selected** to include any of the checked genres or **All selected** to require every checked genre. Several statuses can be selected at once.

## Source settings

| Setting | Default | Effect |
| --- | --- | --- |
| Content rating | All ratings | Applies to search, migration, Popular and Latest. Choose **Exclude 18+** or **Only 18+** to use the site's classifications. A search filter overrides the default for that search. |
| Exact matches first | On | Ignores common edition tags when searching and ranks exact title matches first on the first results page. Explicit sorting keeps the site's order. |
| Preferred edition | Website order | Ranks matching editions, including **Official uncensored**, **Fan uncensored** and **Unofficial**. A label in the search term takes priority. Other matches stay available. |
| Include alternative titles | Off | Shows other names below the synopsis after a details refresh. |
| Show edition labels | On | When no group is listed for a chapter, shows an official, fan or unofficial edition label if the site explicitly names it in the title. Unmarked chapters stay unlabeled. |
| Full-size covers | On | Uses MangaDistrict’s complete cover image where available. Turn it off to reduce image traffic and use smaller previews. |
| Use WebView | Off | Switch on if direct HTML loading fails. Rendering the site may take longer. |

For migration, leave **All ratings** and **Exact matches first** enabled to check for mature listings when the first results page lacks an exact title. The retry keeps the other filters. If it supplies the entire first page, scrolling continues that search. **Exclude 18+** and explicit sorting skip this retry.

MangaDistrict can list official, uncensored and fan editions as separate series. Check the edition and chapter numbers before confirming [a migration](https://tachimanga.app/help/guides/source-migration.html). The source preserves distinct release links, including chapters with the same number. A listing repeated on the same results page appears once. Titles remain separate so you can choose the exact series and scanlator you want.

## Reading and updates

A library refresh checks the website for chapters. A new chapter needs no extension update. MangaDistrict provides the cover and reader images. The source checks the available sizes in direct mode and WebView and prefers the original cover where available. It keeps a better copy of the same artwork if a refresh only offers a smaller preview. It requests the complete chapter in **List style**.

If a chapter list is incomplete, refresh it or check the site in WebView. Volume-qualified chapter links are supported, including the two quality variants used by some uncensored titles. If a verification screen appears, complete it on the website. The source checks for gaps in numbered pages and discrepancies in chapter counts. If the site asks you to wait, retry after the indicated time. The extension does not automatically retry those requests.

## Developer check

Run `./test.ps1 -Source mangadistrictweb` in PowerShell 7.4 or newer. This loads the signed package with Tachimanga's public host interfaces and tests the source using synthetic HTML in [tests/sites/district](../../tests/sites/district). It also executes the embedded WebView code in a desktop DOM. These tests do not require a manga account or a connection to MangaDistrict.
