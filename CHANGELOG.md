# Changelog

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
