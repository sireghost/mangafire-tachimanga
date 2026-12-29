# MangaDistrict Merge

Open a single title and choose among matching editions in **Scanlators**. The separate [MangaDistrict Web](../mangadistrictweb/README.md) source keeps every edition on its own page.

[Open MangaDistrict](https://mangadistrict.com/) · [Tachimanga repository](https://github.com/sireghost/mangafire-tachimanga/raw/master/index.pb)

In **Browse → Extensions**, enable **English** and allow mixed-content sources. Install **MangaDistrict Merge** from this store. It has a blue two-page merge icon. You can keep MangaDistrict Web installed beside it.

Search by name to find editions. Paste a filtered search or archive link to reuse the site’s genre, status, creator, year, sort and rating selections. Tachimanga starts on the first page. A link without an explicit rating uses the saved default. A direct series or chapter link opens the individual listing.

If the first search is empty and a retry finds several pages, the extension uses that search and its filters when you scroll. A new search starts again with your chosen rating.

## What is merged

The source checks candidates together on the same results page. It combines them only when all the following checks pass.

- The normalized titles are exactly the same after removing an edition tag such as `(Official)`, `(Uncensored)` or `(Uncensored Fan Edition)`.
- All candidates return complete details and the same author. Missing or placeholder names such as “Unknown” leave the results separate.
- When both pages provide an artist, the artist values match exactly. A missing artist value does not create a match by itself.

The comparison preserves punctuation, literal subtitles, years and names in parentheses. Only complete, recognized tags at the edges are removed. A related name, publisher or alternative title cannot create a merge.

Common edition labels appear as follows.

| Site label | Chapter scanlator label |
| --- | --- |
| No edition label | `Unlabeled` |
| `(Official)` or `(Lezhin Official)` | `Official` |
| `(Uncensored)` | `Uncensored` |
| `(Official Uncensored)` | `Official · Uncensored` |
| `(Uncensored Fan Edition)` | `Fan · Uncensored` |
| `(Unofficial)` | `Unofficial` |
| `(Fan)` | `Fan` |

MangaDistrict's current autocomplete index contains many other parenthesized values such as author names, years and studio names. Those are not treated as edition labels. A title such as `Zetman (1994)` remains a separate title, while `Zetman (Official)` can be grouped with the same work when its author and artist metadata match.

## Chapter list

Every contributing series keeps its original chapter URL. The chapter list is sorted by chapter number and date, and each row includes the edition label plus the site's scanlator when one is present. For example, a row can show `Official · Example Scans`. Same-number chapters from different editions remain available so you can choose the edition or scanlator in Tachimanga's chapter filter.

If two editions share the same label, the chapter list adds a distinguishing suffix. When the website changes the order of the cards, the same set of series keeps the same address. Existing merged titles keep their previously saved address.

A details refresh checks the current covers from the contributing editions. When two covers are equally suitable, it favors the existing artwork with the latest link. If the website replaces that artwork, a new cover can take its place. If no edition supplies a cover, the extension can keep the previous link.

Both direct loading and WebView can reuse complete chapter lists from the credit check for one first open within 30 seconds. In WebView, the visible release count must match every row. If any list is incomplete, the search can finish with the title details and the extension loads the chapters on open.

A saved refresh checks every contributing series again. If at least 20% of an edition’s saved releases disappear, the extension rechecks just that edition once. This works even if new chapters take their place. An empty saved edition, conflicting release lists or conflicting credits stop the refresh. Check the listings in WebView and try again later.

## Settings

| Setting | Default | Effect |
| --- | --- | --- |
| Content rating | All ratings | Default for Popular, Latest, search and migration. |
| Exact matches first | On | Ranks exact title matches first and ignores edition tags in the search term. |
| Preferred edition | Website order | Ranks matching editions, including **Official uncensored**, **Fan uncensored** and **Unofficial**. A label in the search term takes priority. Other matches stay available. |
| Merge exact title editions | On | Turns the strict title, author and artist merge on or off. Refresh a search or title after changing it. |
| Include alternative titles | Off | Shows other names below the synopsis after a details refresh. It has no effect on which editions are grouped. |
| Show edition labels | On | Applies edition labels to ungrouped chapters on a single series page. |
| Full-size covers | On | Checks the available image sizes in direct mode and WebView and prefers the original cover. |
| Use WebView | Off | Uses the rendered website if direct HTML loading fails. |

## Updates

Changing the merge setting affects new searches. It leaves existing saved entries in place. Back up the library and review the edition and chapter numbers before using source migration.

New chapters appear after a normal library refresh. You do not need a new extension package for every chapter. Update this extension only when its version changes in **Browse → Extensions**.

## Developer check

Run `./test.ps1 -Source mangadistrictmergeweb` in PowerShell 7.4 or newer. The test suite checks strict matching, author mismatch rejection, edition scanlator labels, direct loading, WebView behavior and reader page parsing.
