# Comix Web

Search all three supported domains from one source. Each release keeps its group and its own link by default.

[Official Comix domain list](https://comix.name/) · [Tachimanga repository](https://github.com/sireghost/mangafire-tachimanga/raw/master/index.pb)

In **Browse → Extensions**, enable **English** and allow mixed-content sources. Install **Comix Web** with the teal speech bubble and open book.

## One source for three domains

The [Comix hub](https://comix.name/) lists [comix.li](https://comix.li/), [comix.st](https://comix.st/) and [comix.ws](https://comix.ws/). Choose one in **Comix domain**. Saved series and chapter links work across these domains, so there is no need to migrate your library when you switch. Refresh a title to update its cover address.

## Search and migration

* **Popular** uses the most viewed titles over the last 30 days. **Latest** follows the latest updates.
* Enter a title or paste a Comix series or chapter link. A chapter link opens the series. Leave **All ratings** enabled to cover the full catalog during [library migration](https://tachimanga.app/help/guides/source-migration.html). Confirm the series, edition and chapter numbers before accepting a match.
* **Filters** includes content rating, sort order, type, genre, format, tags, demographic, status, chapter count and release year. Tap a genre, format or tag to include or exclude it. Choose **All selected** or **Any selected** for the included options. Exclusions apply in either mode.
* To search by creator or a tag missing from the list, open the credit or tag on Comix and copy the filtered **Browse** URL. Paste it into the extension’s search box. The link supplies the filters. If it has no content rating, the source default applies. Results start on the first page.

For example, to find manhwa about second chances, select **Manhwa** in Types, include **Regression** and **Time Rewind** under Tags, then choose **Any selected**. You can also exclude a tag such as **Tragic Past**. The extension includes 31 genres, 9 formats and 31 tags. Comix lists **Full Color** separately as both a format and a tag.

## Source settings

| Setting | Default | Effect |
| --- | --- | --- |
| Comix domain | comix.li | Switch between the three supported reader domains. Check the hub for service changes. |
| Content rating | All ratings | Applies to Popular, Latest, search and migration. Filters can narrow the rating for one search. Comix assigns the ratings. |
| Exact matches first | On | Ignores common edition tags and puts matching titles first on the first page. Explicit sorting preserves the site order. |
| Full-size covers | On | Prefers the 600-pixel cover when the site supplies one. Turn off to use smaller previews. |
| Include alternative titles | Off | Shows other names below the synopsis after a refresh. |
| Label uncredited releases | Off | Adds **Unknown Group** in Scanlators for chapters with no group credit. Refresh the chapter list after changing this. |
| Merge duplicate chapters | Off | Keeps every distinct release by default. When on, combines releases of the same numbered chapter. Separate volumes with conflicting numbering, prologues and specials remain separate. |
| Prefer official releases | Off | When merging, chooses a release marked official by Comix if available. Otherwise the first release in site order wins. |
| Fast chapter refresh | On | Reuses saved history for up to 24 hours after a full scan if chapter links, order and count match. Merging always requests a full list. |

**Before enabling merging**, check any downloads or reading progress tied to a particular translation. Tachimanga can remove hidden releases from the active chapter list when it refreshes. Switching merging off and refreshing restores available releases, but progress or downloaded files for a hidden release might not be restored. The extension uses the site’s official marker and credited translation groups. A missing credit never implies an official release.

## Reading and updates

A library refresh checks for new chapters. Extension updates are separate. A publication can be finished while some chapters are still missing on Comix. If the site shows an incomplete badge, the synopsis includes the available chapter count and the extension reports **Publishing finished**. Different translations can bring the number of releases above that count. A long series can take longer on first open because Comix shows 20 releases at a time. If a release moves into the newest pages from the saved list, the source can request a full list to avoid duplicates.

The source waits for the **All groups** selection and the corresponding chapters before collecting releases. It tries to restore the previous group afterwards. If a group menu cannot be read or a chapter search is active, clear that search and select **All groups** in WebView. A changed sort order or a missing range stops a partial list from overwriting saved progress.

Fast refresh may miss a change confined to older pages until the next full scan. To check for such changes immediately, switch off **Fast chapter refresh**, refresh the series once, then switch it back on.

When a title or release address changes, matching site IDs let the extension open the new link while keeping the saved address for reading progress.

With duplicate merging off and at least two saved releases, a refresh rechecks the list once if at least 20% of the saved links disappear. Reordering and renaming releases with the same site IDs do not trigger this check. Conflicting lists stop the refresh.

The source uses Tachimanga’s WebView for the catalog and reader. It follows numbered controls for both single pages and long strips, waits for slow images and checks that every numbered page is present. Tachimanga receives the image links supplied by Comix. If a reader fails, reopen the chapter to request fresh links. If the site shows verification, open it in WebView and complete any required check. If a specific domain is unavailable, choose another in source settings.

## Developer check

Run `./test.ps1 -Source comixweb` in PowerShell 7.4 or newer. The test loads the signed package under Tachimanga’s public host interfaces and runs its browser scripts against [synthetic pages](../../tests/sites/comix). It covers domain changes, ratings, catalog links, incomplete chapter lists, duplicate releases, refreshes and page order. It needs no Comix account or live catalog connection.
