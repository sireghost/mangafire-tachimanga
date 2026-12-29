# Changelog

## Covers and merged title links · 29 December 2026, fourth update

Refresh **Browse → Extensions** and tap **Update** for each source you use. This includes the earlier December 29 fixes. Refresh a title’s details online to pick up a new cover or a renamed edition.

- **MangaFire Web 1.6.20** remembers where each merged edition moved after a details refresh. WebView and later refreshes use those addresses while the saved library links stay the same. A refresh stops if two editions redirect to the same page or exchange addresses.
- **MangaFire Web 1.6.20 and MangaDistrict Merge 1.6.11** can replace a retired cover on a merged title and pick up a fresh link for the same artwork.
- **MangaDistrict Web 1.6.25 and MangaDistrict Merge** use a fresh cover link when the site changes its query, even if an older link advertised a larger image.
- **Comix Web 1.6.12, ToonGod Web 1.6.12 and MangaFire Web** can keep a previous cover link when the new details omit a usable poster. All five sources skip AVIF loading images.

## Late reader images · 29 December 2026, third update

Refresh **Browse → Extensions** and tap **Update**. The update includes the earlier December 29 fixes. If a chapter ended early, reopen it online to request its page list again.

- **MangaDistrict Web 1.6.24, MangaDistrict Merge 1.6.10 and ToonGod Web 1.6.11** check the last page even when the website has only supplied a fallback image for browsers with JavaScript disabled. WebView waits for the page to load. MangaDistrict’s direct mode asks you to retry an incomplete response.
- **MangaFire Web 1.6.19 and Comix Web 1.6.11** skip temporary image links while the site marks the page as loading. If the page needs to be selected before it loads, the reader can still navigate to it.

## Saved releases and reader fixes · 29 December 2026, second update

Refresh **Browse → Extensions** and tap **Update** for each source you use. This update includes the earlier December 29 changes.

- All five sources recheck an unfiltered list when at least 20% of the saved releases disappear, even if the total increases. For example, with ten releases saved, two missing links trigger a second check even when two new ones arrive. The comparison runs on the device. It ignores reordering and recognizes stable release IDs on MangaFire and Comix.
- The check applies to editions with at least two saved releases. A second result must restore the missing links or confirm the changed set. Conflicting results stop the refresh. A confirmed removal can still affect progress and downloads.
- **MangaFire Web 1.6.18 and Comix Web 1.6.10** allow up to five seconds for a repeated image link to change after turning a page. This also works when the site replaces the entire image element. Two pages can still use the same artwork.
- All five readers, including **ToonGod Web 1.6.10**, ignore extra copies of the reader or its controls inside hidden sections and ad containers.
- **MangaDistrict Web 1.6.23 and MangaDistrict Merge 1.6.9** keep the longest server-requested wait when multiple direct requests finish out of order. This prevents a refresh from contacting a busy site too soon.
- The [Windows checker](docs/MAINTENANCE.md) honors server waits across restarts, including waits from cover and reader image requests. It shows when a live check can resume.

## Reader and library updates · 29 December 2026

Refresh **Browse → Extensions** and tap **Update** for each source you use. Keep the existing store and library.

- When a previously saved, unfiltered chapter list shrinks by 20% or more, all five sources check it again before accepting a shorter list. Conflicting short lists stop the refresh. A confirmed removal can still take effect.
- **MangaFire Web 1.6.17** preserves the chapter addresses of merged editions through repeated title renames, including releases added between renames.
- **MangaFire Web 1.6.17 and Comix Web 1.6.9** wait for conflicting page counts to settle. When the reader reuses an image slot, the extension waits for the new page to load before saving its link. Two pages can still use the same artwork.
- **MangaDistrict Merge 1.6.8** can open matching editions without loading every title twice in WebView. A saved refresh still checks each edition.
- **MangaDistrict Web 1.6.22, MangaDistrict Merge 1.6.8 and ToonGod Web 1.6.9** recognize more chapter totals and prefer the book’s title and credits over headings and credits in other widgets.
- All five sources read image options with an implied 1× size and preserve commas inside image addresses.

The [Windows checker](docs/MAINTENANCE.md) now flags missing release links even when the total number of chapters stays the same or grows. It also compares MangaDistrict chapter names and translation groups across both loading modes and distinguishes page numbers from HTTP errors.

## Windows checker · 29 December 2026

Double-clicking [check.cmd](docs/MAINTENANCE.md) checks all five extensions with AI off. Optional OpenAI or local Gemma advice requires an explicit command. This change needs no phone update.

## Website compatibility · 28 December 2026

Refresh **Browse → Extensions** and tap **Update**. The new fallback rules run on the phone and keep existing settings, library addresses and edition choices.

- **MangaFire Web 1.6.16** recognizes absolute title links, numbered chapter links with a changed class and numbered reader images inside page slots. It can recover a missing poster from site metadata.
- **Comix Web 1.6.8** can recover title and cover information when the usual page elements move. It recognizes alternate chapter links and page counts while preserving group labels and release order.
- **MangaDistrict Web 1.6.21, MangaDistrict Merge 1.6.7 and ToonGod Web 1.6.8** recognize linked catalog headings, additional chapter count formats and numbered images after layout changes. A partial list such as 4 of 6 still needs all six releases.
- All five sources recognize additional image attributes used for lazy loading. The reader still accepts images only from approved hosts.
- A separate [Windows site check](docs/MAINTENANCE.md) can test the signed packages on demand. Optional local Gemma suggestions require review.

## Reader and cover update · 27 December 2026

The same store URL now points to a single release for all five extensions. **Browse → Extensions → Update** still works for each extension individually.

- **MangaFire Web 1.6.15** waits for slow pages, late language and chapter type menus, and the chapter list for the selected language. It looks for larger poster images when the site supplies several sizes.
- **Comix Web 1.6.7** waits for the selected translation group to load, checks page numbers in partially loaded strips and gives slow pages time to appear before retrying.
- **MangaDistrict Web 1.6.20 and MangaDistrict Merge 1.6.6** keep the working search and filters when you move to the next page after a retry. The two sources continue to handle editions separately. Both check for larger cover images in direct mode and WebView.
- **ToonGod Web 1.6.7** continues successful search retries on later pages, checks for stale results and considers additional cover sizes.

## Library and search update · 27 December 2026

- Share identical requests while they are loading and keep separate results for each caller. Different filters and ratings stay independent.
- Preserve known dates for releases that still display relative upload times. Keep all distinct chapter links by default.

### MangaFire Web 1.6.14

- Include or exclude genres, themes, formats and demographics. Select multiple types and statuses, or paste a filtered Browse or creator link.
- Add an optional **Include alternative titles** setting per language. Preserve parenthetical subtitles and use stricter matching for optional title grouping.
- Load fewer images while searching and use Tachimanga’s built-in reader image requests. Follow the reader’s visible page range and restore the starting page when possible.
- Wait for the requested catalog page and language. Collect all chapter types, check incomplete or reordered lists and retain progress links when a series slug changes.

### MangaDistrict Web 1.6.19

- Keep each edition separate and add **Official uncensored**, **Fan uncensored** and **Unofficial** to preferred edition choices.
- Fix the All ratings migration retry when the app supplies a populated filter list. Keep the other filters and respect explicit sorting.
- Accept pasted search links, optionally show alternative titles and preserve higher-resolution versions of the same cover.
- Reduce work while parsing long lists, handle nested volume links and check for partial chapters.

### MangaDistrict Merge 1.6.5

- Check the exact title, author and compatible artist credits for every candidate. Keep literal subtitles, conflicting credits and incomplete candidates separate.
- Keep a stable library address when results change order. Preserve existing addresses and distinguish repeated labels in **Scanlators**.
- Reuse verified chapter lists for one immediate first open in direct mode. Recheck all contributing series on a saved-list refresh.
- Include the MangaDistrict migration, preferred edition, cover, filter link and alternative title improvements. MangaDistrict Web remains a separate source.

### Comix Web 1.6.6

- Add five tag filters and an optional **Label uncredited releases** setting for selecting **Unknown Group** in Scanlators.
- Distinguish finished publications with missing chapters and show availability when Comix lists it.
- Read all groups when possible and try to restore the previous group afterwards. Check for active searches, changes of sort order and incomplete lists.
- Keep existing library addresses after verified site renames. Improve cover selection and visit fewer reader positions when nearby pages are already loaded.

### ToonGod Web 1.6.6

- Paste filtered ToonGod search and archive links. Keep the chosen filters and rating while Tachimanga controls pagination.
- Fix targeted migration retries with populated All ratings filters, retain aliases across duplicate cards and preserve literal subtitles.
- Prefer the requested cover size and wait for late chapter information. Detect missing image slots and incomplete uncounted releases before returning a list.

## Comix Web 1.6.5, MangaDistrict Web 1.6.18, MangaDistrict Merge 1.6.4 and ToonGod Web 1.6.5

- Prefer a later full-size cover when duplicate catalog cards first expose only a thumbnail.
- Keep the first non-empty cover when duplicate cards provide equivalent image sizes.
- Avoid a second mature-title migration request on ToonGod when alias-aware results are already present.
- Add regression coverage for duplicate-card cover selection in Comix and ToonGod WebView catalogs.

## MangaFire Web 1.6.13

- Select the largest available poster from `srcset` when MangaFire provides multiple cover sizes.
- Bump the cover cache key so existing installations request the refreshed high-resolution cover instead of reusing an older thumbnail.

## MangaDistrict Merge 1.6.3

- Remove only complete, recognized edition tags during exact-title merging.
- Preserve parenthesized title text such as `(Official Release)` and `(Uncensored Version)`.

## MangaDistrict Web 1.6.17 and MangaDistrict Merge 1.6.2

- Select the highest-resolution cover from `srcset` when MangaDistrict does not expose a dedicated full-size cover attribute.
- Keep the existing full-size cover preference and the smaller-cover setting.

## MangaDistrict Merge 1.6.1

- Add a separate MangaDistrict package so the existing MangaDistrict Web source remains unchanged.
- Merge only same-page candidates with the same normalized title after removing edition tags, a non-empty exact author match and compatible artist metadata.
- Keep plain, official, uncensored, fan and official-uncensored releases as distinct chapter links under `Unlabeled`, `Official`, `Uncensored`, `Fan` and combined edition labels.
- Keep unrelated titles separate when an author or artist check fails.

## MangaDistrict Web 1.6.16

- Add a **Full-size covers** setting for MangaDistrict. It is enabled by default and can be turned off to reduce image traffic.
- Keep full-size cover selection and duplicate-card quality handling when the setting is enabled.

## MangaDistrict Web 1.6.15

- Keep the highest-quality cover when MangaDistrict repeats a title card with different image URLs.
- Preserve the full-size cover when duplicate results arrive in a different order.

## MangaDistrict Web 1.6.14

- Prefer MangaDistrict’s full-size cover image over the smaller `og:image` thumbnail on title pages.
- Retry an All ratings migration search with the explicit mature parameter when the first page has no exact title, even if it contains unrelated results.
- Keep unrelated first-page matches while adding mature results, so migration can choose the exact series.

## MangaDistrict Web 1.6.13

- Remove MangaDistrict title merging and its settings entry completely.
- Keep official, uncensored and fan series as separate results with their original chapter lists.
- Keep legacy `merged:` library URLs readable by updating them from their first source path. Re-add those titles to split them cleanly.

## MangaDistrict Web 1.6.12

- Revert alternate-name merging based on MangaDistrict publisher IDs, which are shared by unrelated series.
- Keep title-variant merging limited to normalized matching titles to avoid false merges and duplicate chapter lists.

## MangaDistrict Web 1.6.11

- Prevent unrelated series from merging just because MangaDistrict assigns them the same publisher release ID.
- Require matching author and artist metadata when using the release ID for alternate-title matching.

## MangaDistrict Web 1.6.10

- Label every merged title variant so Tachimanga always has a selector, including pages without explicit official or uncensored tags.
- Match alternate title names that share MangaDistrict’s release identifier.
- Keep distinct chapter links available under each edition label.

## MangaDistrict Web 1.6.9

- Support MangaDistrict chapter links that include a volume segment, such as `v1/chapter-10_1`, so uncensored and quality-variant titles load instead of reporting an incomplete chapter list.
- Keep edition labels available for direct and merged titles after those nested chapter paths are parsed.

## Comix Web 1.6.4, MangaDistrict Web 1.6.8 and ToonGod Web 1.6.4

- Reduce direct HTML parsing work by reusing selectors and avoiding a duplicate JSON object for every MangaDistrict chapter.
- Fetch merged MangaDistrict title variants concurrently while preserving chapter order and scanlator labels.
- Cache stable Madara title metadata during WebView chapter-list polling and start the first browser check sooner.
- Retry a first-page All ratings miss once with the site's explicit 18+ parameter to improve bulk migration matches.
- Skip thumbnail downloads for catalog and chapter-list WebViews while keeping reader image loading enabled.
- Prefer mature static cover variants when a site exposes them, avoiding a smaller default thumbnail.
- Label merged MangaDistrict chapters by their source edition, including combined labels such as Official · Uncensored, so Tachimanga's scanlator filter can select each edition.
- Recognize combined parenthetical edition tags when normalizing migration searches and merged-title matches.
- Populate merged-edition scanlator labels from series slugs when the detail page omits its parenthetical edition tag.
- Label an untagged base edition as Official or Original when it is merged with an explicitly labeled edition, so both titles remain selectable.
- Keep all source IDs and existing library URLs unchanged.

## MangaDistrict Web 1.6.2

- Add the opt-in **Merge title variants** setting. Matching official, fan and alternate MangaDistrict series are combined into one chapter list.
- Keep every distinct chapter URL and preserve scanlator names. Edition labels are used when the site supplies them.
- Keep the setting off by default because existing downloads and reading progress remain tied to their original chapter URLs.

## Comix Web, MangaDistrict Web and ToonGod Web 1.6.1

- Add three separately installable English extensions to the existing store. Keep MangaFire Web 1.6.12 and its seven source IDs unchanged.
- [Comix Web](sources/comixweb/README.md) supports three domains through one source, filtered Browse links, tags, release groups, optional chapter merging and fast refresh.
- [MangaDistrict Web](sources/mangadistrictweb/README.md) supports direct loading, optional WebView, genre combinations and preferred editions.
- [ToonGod Web](sources/toongodweb/README.md) supports alias matching, original cover sizes, content filters and WebView reading.
- Keep distinct releases and search all ratings by default. Each source saves its own settings.
- Verify every release and source ID in the protobuf and legacy indexes. Publish independent release tags so each extension can update separately.

## MangaFire Web 1.6.12

- Add an opt-in **Merge title variants** setting for matching official, uncensored and alternate MangaFire titles.
- Keep every distinct chapter link from the merged pages and label chapters with their edition and scanlator, including `official · uncensored`.
- Recognize combined parenthetical edition tags during migration and title matching.

## MangaFire Web 1.6.11

- Publish the signed APK and JAR as versioned GitHub release assets. Provide matching protobuf and ProtoJSON indexes and keep the legacy feeds available.
- Support clients that look for the GitHub `repo` branch. Existing repository URLs continue to work.
- Put the text Android manifest first in the JAR, use an explicit factory class and sign the JAR with Android v1 signing. Keep the same signing certificate, package and seven source IDs.
- Check the advertised source IDs against the running extension in host tests. Reading, search and chapter settings are unchanged.

## 1.6.10

- Add six persistent Tachimanga source settings for each language. Select a default content rating, prefer volume releases, merge duplicates, prioritize official releases, control fast refresh and retry missing titles.
- Keep both release types by default. Refresh the chapter list after changing which releases to show. The extension rechecks the full list when release settings change.
- Apply saved rating choices to Popular, Latest, search and migration. A search-specific rating takes priority.

## 1.6.9

- Ship a UTF-8 XML manifest in the repository JAR to fix the prolog error. Keep the APK manifest in Android format. Mark the mixed catalog consistently in both packages.
- Use MangaFire’s loading indicator to advance chapter pages sooner. Allow searches and reading during a refresh and adapt reader navigation to the number of images on screen.
- Recheck the latest releases on every chapter request. Reuse an intact, recently checked history only after matching the last 20 freshly fetched links in order. Rescan the full history after 24 hours.
- Improve default migration searches with exact matches first, common edition tags removed from search terms and a targeted rating search on a miss. Preserve explicitly selected filters.
- Show the running version at the bottom of Filters to identify manually imported builds.

## 1.6.8

- Speed up routine chapter refreshes by stopping after the first contiguous 20-chapter match.
- Shorten WebView stabilization waits while preserving page replacement checks.

## 1.6.7

- Make All ratings the default search rating so adult titles appear during Tachimanga library migration.
- Keep Safe, Suggestive, Erotica and Pornographic choices available as explicit filters.

## 1.6.6

- Expose `official` and `unofficial` scanlators for every chapter so Tachimanga's scanlator filter can separate them.

## 1.6.5

- Add a cover-variant to each manga URL so Tachimanga creates a fresh cover cache record instead of reusing an older low-resolution entry.

## 1.6.4

- Route full-size covers through MangaFire's canonical CDN host so Tachimanga receives a new cache key instead of an older 100×150 thumbnail entry.

## 1.6.3

- Use MangaFire's full-size poster URL for catalog and title covers.
- Add a versioned cache-busting query so Tachimanga does not reuse an older 100×150 thumbnail after an upgrade.
- Handle lazy-loaded poster attributes and ignore placeholder images.
- Keep the expanded content-rating, genre and catalog filters from 1.6.2.

## 1.6.2

- Added content-rating, genre, type, status, year, chapter-count and sort filters.
- Changed catalog covers from MangaFire's 100×150 thumbnail URL to the original poster URL.
