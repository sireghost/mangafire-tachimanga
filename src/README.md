# MangaFire Web

[Install the shared store](../README.md) and enable **Multi** in **Browse → Extensions**. Choose your reading language in **Browse → Sources**.

[MangaFire](https://mangafire.to/) accepts a name, title link, chapter link or filtered **Browse** link in search. You can paste a creator’s Browse link to see their work in your chosen source language. Tachimanga starts with the first page. To confirm the running build, check the bottom of **Filters**.

Select several types or statuses, then include or exclude genres, themes, formats and demographics. **Match selected tags** lets you choose all or any within supported groups. Use **Recently updated** for the site’s update order. Invalid date or chapter ranges are flagged before a request is sent.

## Source settings

Open the settings for **MangaFire Web** in the language you use. Each language saves its own choices. If the screen was open during an update, reopen it or tap **Refresh**.

| Setting | Default | Effect |
| --- | --- | --- |
| Content rating | All ratings | Sets the default for Popular, Latest, search and migration. Filters can override it for one search. |
| Prefer volume releases | Off | Keeps chapters with volume labels when present. Series without those labels keep all releases. |
| Merge duplicate chapters | Off | Keeps both releases by default. When on, combines official and unofficial releases of the same numbered chapter. |
| Merge title variants | Off | Groups editions on the first search page when their base titles match exactly and at least one carries a recognized edition label. Check the match before adding it. |
| Prefer official chapters | Off | Chooses official releases when merging. When off, unofficial releases take priority. Single releases stay visible either way. |
| Fast chapter refresh | On | Checks the latest releases and reuses a complete, matching history for up to 24 hours. Turn off to check every page. |
| Retry missing titles | On | With All ratings and default filters, looks for an exact 18+ match when the first search page lacks one. |
| Include alternative titles | Off | Adds the site’s other names below the synopsis on a details refresh. |

After changing release settings, refresh the chapter list. If the site renames a title, the extension keeps the existing chapter addresses for progress and opens the updated links when their series and release IDs match. Merged titles track each edition separately, including chapters added between two renames.

On a details refresh, a merged title saves each edition’s verified destination for future refreshes and WebView. The library address stays the same. If two editions now lead to the same listing or one takes another’s address, the refresh stops. Check the listings in WebView before making changes to your library.

For an unfiltered edition with at least two saved releases, the extension checks again if at least 20% of those releases disappear. New chapters can hide a loss in the total count, so it compares release IDs. Conflicting lists stop the refresh.

## What it supports

- English, French, Japanese, Spanish, Latin American Spanish, Portuguese and Brazilian Portuguese, subject to availability on the site.
- Monthly Popular, Latest, title search, direct title or chapter links, content-rating, genre, type, status, year, chapter-count and sort filters. The content-rating filter includes Erotica and Pornographic 18+ choices.
- Cover, synopsis, credits, genres, publication status and chapter dates. Duplicate chapter numbers keep their separate links. Chapters expose `official` and `unofficial` scanlators so Tachimanga can filter them separately.
- Covers consider the larger poster sizes the site advertises, including images offered for high-density screens. Existing cache identifiers stay the same. The source image and Tachimanga’s cache determine the visible resolution.
- Numbered chapter lists, paged readers and vertical strips. The extension requests all chapter types in your language and presents newest chapters first. It waits for late language and chapter type menus, then tries to restore your previous selections. The reader waits for slow pages before retrying navigation.
- When **Merge title variants** is enabled, matching editions share one library title and the scanlator filter can select labels such as `official`, `uncensored` and `official · uncensored`.

## If something does not load

The extension uses MangaFire’s normal web interface inside Tachimanga's WebView. A long series can take longer on the first visit because the site returns only 20 releases at a time. On later refreshes, the extension checks the latest releases and reuses a complete, matching history for up to 24 hours. An expired or incomplete history gets a full scan.

- If MangaFire returns **403** or **429**, check the same page in the app’s WebView. Complete any normal verification there or try again later. An unavailable page on the website can also be unavailable in the extension.
- If an old page link expires, reopen the chapter so MangaFire can supply fresh image links.
- Loading a chapter can affect MangaFire's own reading history. The extension restores the site's original language selection after collecting a list when that option is available. It does not need your password or an API key.
- Report the title link, affected language, chapter number, app version and exact error if something fails. Keep login cookies and temporary image links private.
