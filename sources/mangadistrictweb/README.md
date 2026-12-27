# MangaDistrict Web

This release adds edition-aware merged titles with reliable scanlator filters, labels untagged variants, guards alternate-name matching with author and artist metadata, supports volume-qualified chapter links used by uncensored quality variants, includes a fallback label for an untagged base edition, a targeted mature-title search retry, reduces direct HTML allocations, skips metadata thumbnails and prefers mature cover variants.

[Open MangaDistrict](https://mangadistrict.com/) · [Tachimanga repository](https://github.com/sireghost/mangafire-tachimanga/raw/master/index.pb)

In **Browse → Extensions**, enable **English** and allow mixed-content sources. Install **MangaDistrict Web** from this store. The purple icon shows a skyline over an open book. A different Manga District extension can stay installed.

## Finding titles

Use **Popular**, **Latest**, or a title search. You can paste a MangaDistrict series or chapter link into search to open its series. A search for a title in another language may work when the website lists that title as an alternative name.

**Filters** offers content rating, sort order, genre combinations, status, author, artist and release year. Choose **Any selected** to include any of the checked genres or **All selected** to require every checked genre. Several statuses can be selected at once.

## Source settings

| Setting | Default | Effect |
| --- | --- | --- |
| Content rating | All ratings | Applies to search, migration, Popular and Latest. Choose **Exclude 18+** or **Only 18+** to use the site's classifications. A search filter overrides the default for that search. |
| Exact matches first | On | Ignores common edition tags when searching and ranks exact title matches first on the first results page. Explicit sorting keeps the site's order. |
| Preferred edition | Website order | Ranks official, uncensored or fan editions first among otherwise matching titles. A label in the search term takes priority. All matching editions remain available. |
| Show edition labels | On | When no group is listed for a chapter, shows an official, fan or unofficial edition label if the site explicitly names it in the title. Unmarked chapters stay unlabeled. |
| Merge title variants | Off | Combines matching official, fan and alternate series entries into one chapter list. Each chapter keeps its scanlator and gets an edition label such as Official, Uncensored or Official · Uncensored. |
| Use WebView | Off | Switch on if direct HTML loading fails. Rendering the site may take longer. |

MangaDistrict can list editions as separate series. Check the edition and chapter numbers before confirming [a migration](https://tachimanga.app/help/guides/source-migration.html). The source preserves distinct release links, including chapters with the same number. A listing repeated on the same results page appears once.

Turn on **Merge title variants** to combine matching entries such as an official title and an unofficial or alternate title. The setting groups results with the same normalized title words, then fetches each series page and keeps every distinct chapter link. Tachimanga can then filter the merged list by labels such as **Official**, **Uncensored**, **Official · Uncensored**, or a site's scanlator. Leave it off when the site uses similar names for genuinely different series. Refresh the title after changing the setting. Existing downloads and progress remain tied to their original chapter links, so back up before enabling it.

## Reading and updates

A library refresh checks the website for chapters. A new chapter needs no extension update. MangaDistrict provides the cover and reader images. The source uses its original cover link where available and requests the complete chapter in **List style**.

If a chapter list is incomplete, refresh it or check the site in WebView. Volume-qualified chapter links are supported, including the two quality variants used by some uncensored titles. If a verification screen appears, complete it on the website. The source checks for gaps in numbered pages and discrepancies in chapter counts. If the site asks you to wait, retry after the indicated time. The extension does not automatically retry those requests.

## Developer check

Run `./test.ps1 -Source mangadistrictweb` in PowerShell 7.4 or newer. This loads the signed package with Tachimanga's public host interfaces and tests the source using synthetic HTML in [tests/sites/district](../../tests/sites/district). It also executes the embedded WebView code in a desktop DOM. These tests do not require a manga account or a connection to MangaDistrict.
