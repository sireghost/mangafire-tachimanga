# Checking the extensions

The extensions use built-in fallback rules every time a page opens. They can still recognize known titles, chapter links and images after some small markup changes. A major redesign or a new image host can require an extension update. No phone extension connects to Ollama or downloads replacement code.

## Run a check on Windows

After the one-time setup below, double-click **check.cmd**. It checks all five signed extensions once and prints a result for each. The window stays open until you press a key. The check runs on this PC and stops when finished. It installs no background service and sends no notifications.

| Result | What to do |
| --- | --- |
| **pass** | The sample worked. Other titles, languages or chapters can behave differently. |
| **blocked** | The site refused a request or asked for verification. Check access in the app’s WebView. Respect rate limits. |
| **unverified** | A sample was missing or a server, network or browser problem interrupted the check. Retry later. |
| **review** | The parser may need a change. Reproduce the problem with a small test before releasing a fix. |
| **skipped** | An earlier step prevented that check. |

The most recent live and offline summaries are separate files in `build/sitecheck/`. A check of one extension has its own file, such as `live-comixweb.json`, so it preserves the last full report. Reports contain versions, status codes, counts, timings, image formats and optional local suggestions. They exclude website HTML, cookies, browsing history, media URLs and the model name. The folder is ignored by Git.

If the main Comix site times out or has a server outage during search, chapter loading or reading, the checker can test the other domains already supported by the extension. It stops on access blocks, rate limits and possible layout changes. A domain is recommended only when all five checks pass. The original failure stays in the report. To use a working domain, select it under **Comix domain** in the source settings. Your library stays in place.

The first successful live sample establishes a local count for each title and chapter. Later checks flag a drop of 20% or more for review. A new release starts a separate page count. A blocked request, an offline test or a shorter list cannot replace a known higher count for the same sample. Only the counts and hashed sample paths are kept in `build/sitecheck/counts/`. If you confirm a site deliberately removed releases, you can reset that source by removing its count files.

## What gets tested

The checker verifies each JAR against [the release inventory](../sources/releases.json) and asks the compiled package for its WebView scripts. It opens a fresh phone-sized WebKit session with a fixed, non-explicit public search. It follows only the designated title and one chapter. It checks the chapter links, cover, page list and one reader image. A missing sample stays unverified to avoid opening a different title.

The browser uses local image placeholders for layout. The live check reads up to 64 bytes from one cover and one reader image to verify their file signatures. This checks availability and format. It cannot assess visual quality, prove every image loads or verify an iPhone installation.

Both MangaDistrict packages reuse the same public responses. Each package’s direct parser and WebView parser read the same markup. The checker compares their results, including the chapter links and creator credits. The offline host tests separately exercise edition merging, scanlators and migration.

## Local Gemma advice

Double-clicking enables optional advice. Only a **review** result can load a local Gemma 4 26B model through Ollama on `127.0.0.1:11434`. The inputs are predefined labels and counts of known page elements. No page text, images, local files, browsing history or credentials are supplied. There is no remote model fallback.

Suggestions are plain text. A suggestion can be wrong. The checker cannot execute it, edit source files, sign packages or publish to GitHub. If Ollama is stopped or its reply fails validation, the original findings stay available.

## One-time setup for a fresh checkout

Use Windows, PowerShell 7.4 or newer and Python 3.10 or newer. Run from the repository root. The first command prepares the pinned build dependencies without signing anything.

```powershell
.\build.ps1 -MetadataOnly
python -m venv build/health-env
$env:PLAYWRIGHT_BROWSERS_PATH = '0'
& .\build\health-env\Scripts\python.exe -m pip install playwright==1.66.1
& .\build\health-env\Scripts\python.exe -m playwright install webkit
.\check.cmd --offline
```

## Command line

| Command | Scope |
| --- | --- |
| `.\check.cmd --source all` | All live samples with AI off |
| `.\check.cmd --gemma` | All live samples with optional local advice |
| `.\check.cmd --source comixweb` | One extension with AI off |
| `.\check.cmd --offline` | All synthetic samples with image addresses checked locally |
| `.\check.cmd --help` | Source names and build cache options |

Exit codes are `0` for all passed, `1` for incomplete coverage, `2` for findings requiring review and `3` for setup failure. To test the checker itself, use the same Playwright environment.

```powershell
$env:PLAYWRIGHT_BROWSERS_PATH = '0'
& .\build\health-env\Scripts\python.exe -m unittest discover -s tests -p test_sitecheck.py
```

## Fixing a confirmed change

1. Reproduce the failure in the source’s offline tests with minimal synthetic markup. Keep blocked, loading and incomplete pages separate.
2. Limit the fix to the affected page elements. Preserve source IDs, title and chapter URLs, edition labels, host restrictions and settings.
3. Follow the [build and upgrade checks](DEVELOPMENT.md) with the previous published commit. Repeat the site check on the newly staged packages.
4. Review the results before publishing. Users can then refresh **Browse → Extensions** and tap **Update** in their existing store.
