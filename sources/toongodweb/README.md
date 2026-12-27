# ToonGod Web

Search by title or alternative name, choose cover quality and check new chapters from Tachimanga.

[Open ToonGod](https://www.toongod.org/home/) · [Tachimanga repository](https://github.com/sireghost/mangafire-tachimanga/raw/master/index.pb)

In **Browse → Extensions**, enable **English** and allow mixed-content sources. Install **ToonGod Web**, marked with a gold crown over an open book. It has a separate source ID, so another ToonGod extension can stay installed.

## Searching and migrating

Browse **Popular** and **Latest**, search by name, or paste a ToonGod series or chapter link into the search box. A chapter link opens its series. Paste a filtered search or archive link to reuse the site’s genre, status, creator, year, sort and rating selections. Tachimanga starts on the first page. A link without an explicit rating uses the saved default. **Filters** includes content rating, sort order, genres, publication status, author, artist and release year. Choose **Any selected** or **All selected** when combining genres.

For [library migration](https://tachimanga.app/help/guides/source-migration.html), leave **All ratings** selected if you want to search the whole catalog. The source checks alternative names on the results page and can recognize a romanization paired with a Korean name. When the first page is empty, **Exact matches first** can try the other apostrophe style. With **All ratings**, a missing result can also trigger a targeted search for a mature listing. The website chooses which titles appear. If a title is missing, try another name or paste its ToonGod URL and verify the edition and chapters before confirming the match.

When a mature listing retry supplies the whole first page, scrolling continues that search with your original filters. A fresh search starts again with your chosen rating.

## Source settings

| Setting | Default | Effect |
| --- | --- | --- |
| Content rating | All ratings | Applies to Popular, Latest, search and migration. **Exclude 18+** and **Only 18+** use ToonGod’s classifications. A search filter overrides the default for that search. |
| Exact matches first | On | Ignores common edition tags and puts matching titles and aliases first on the first results page. If a name containing an apostrophe gets no results, it tries the other apostrophe style once and keeps only exact matches. Explicit sorting keeps the site’s order. |
| Full-size covers | On | Checks the sizes offered by the site and prefers the original cover. Switch off to request smaller versions. Existing cached covers may need a refresh. |
| Include alternative titles | Off | Adds the names listed by ToonGod below the synopsis the next time you refresh a title. |

## Reading and updates

A library refresh checks ToonGod for new chapters. You do not need a new extension for a chapter release. Each distinct chapter link is kept, including prologues, decimal chapters, notices and season labels. Chapters without a credited translation group stay unlabeled.

The extension waits for a complete chapter list and checks numbered page slots, including the final image. It uses Tachimanga’s WebView to load the site. The reader receives the page links supplied by ToonGod. If the site shows verification, open ToonGod in WebView, complete any required check and retry. If a title reports an incomplete chapter count or a page gap, allow the website to finish updating and refresh it. The site controls availability and image resolution.

## Developer check

Run `./test.ps1 -Source toongodweb` in PowerShell 7.4 or newer. The test loads the signed package with Tachimanga’s public host interfaces and executes its embedded browser code against [synthetic pages](../../tests/sites/toongod). It checks loading several series and readers concurrently, cancelled requests, both browser callback formats, alternative titles, delayed chapter lists and image order. The fixtures need no ToonGod account or live connection.
