# MangaDistrict Merge

This is a separate MangaDistrict source for users who want edition pages combined. The existing **MangaDistrict Web** source stays unchanged and keeps every series separate. It also selects the largest available `srcset` cover when the site omits a dedicated full-size cover attribute and upgrades duplicate-card cover selection in WebView.

[Open MangaDistrict](https://mangadistrict.com/) · [Tachimanga repository](https://github.com/sireghost/mangafire-tachimanga/raw/master/index.pb)

In **Browse → Extensions**, enable **English** and allow mixed-content sources. Install **MangaDistrict Merge** from this store. It has a blue two-page merge icon. You can keep MangaDistrict Web installed beside it.

## What is merged

The source is deliberately conservative. It combines results only when all of the following are true. Only complete recognized edition tags are removed from the title. Parenthesized text with extra words remains title data.

- The normalized titles are exactly the same after removing an edition tag such as `(Official)`, `(Uncensored)` or `(Uncensored Fan Edition)`.
- The series pages provide the same non-empty author.
- When both pages provide an artist, the artist values match exactly. A missing artist value does not create a match by itself.

The source does not merge titles solely because they sound similar, share a publisher, or have different alternative names. Parentheses are common in MangaDistrict titles for authors, artists, studios, publishers and years. Those values remain part of the title unless the tag explicitly contains an edition marker.

The live catalog currently uses these edition labels most often.

| Site label | Chapter scanlator label |
| --- | --- |
| No edition label | `Unlabeled` |
| `(Official)` or `(Lezhin Official)` | `Official` |
| `(Uncensored)` | `Uncensored` |
| `(Official Uncensored)` | `Official · Uncensored` |
| `(Uncensored Fan Edition)` | `Fan · Uncensored` |
| `(Fan)` | `Fan` |

MangaDistrict's current autocomplete index contains many other parenthesized values such as author names, years and studio names. Those are not treated as edition labels. A title such as `Zetman (1994)` remains a separate title, while `Zetman (Official)` can be grouped with the same work when its author and artist metadata match.

## Chapter list

Every contributing series keeps its original chapter URL. The chapter list is sorted by chapter number and date, and each row includes the edition label plus the site's scanlator when one is present. For example, a row can show `Official · Example Scans`. Same-number chapters from different editions remain available so you can choose the edition or scanlator in Tachimanga's chapter filter.

## Settings

| Setting | Default | Effect |
| --- | --- | --- |
| Content rating | All ratings | Default for Popular, Latest, search and migration. |
| Exact matches first | On | Ranks exact title matches first and ignores edition tags in the search term. |
| Preferred edition | Website order | Ranks official, uncensored or fan results when several separate results remain. |
| Merge exact title editions | On | Turns the strict title, author and artist merge on or off. Refresh a search or title after changing it. |
| Show edition labels | On | Applies edition labels to ungrouped chapters on a single series page. |
| Full-size covers | On | Uses MangaDistrict’s complete cover image where available. |
| Use WebView | Off | Uses the rendered website if direct HTML loading fails. |

## Updates

New chapters appear after a normal library refresh. You do not need a new extension package for every chapter. Update this extension only when its version changes in **Browse → Extensions**.

## Developer check

Run `./test.ps1 -Source mangadistrictmergeweb` in PowerShell 7.4 or newer. The test suite checks strict matching, author mismatch rejection, edition scanlator labels, direct loading, WebView behavior and reader page parsing.
