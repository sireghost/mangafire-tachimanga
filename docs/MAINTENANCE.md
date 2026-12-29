# Checking the extensions

The extensions use built-in fallback rules every time a page opens. They can still recognize known titles, chapter links and images after some small markup changes. A major redesign or a new image host can require an extension update. The phone extensions never use AI or download replacement code.

## Run a check on Windows

After the one-time setup below, double-click **check.cmd**. It checks all five signed extensions once and prints a result for each. **AI is off by default**, even if Ollama is running or an API key is available. The window stays open until you press a key. It installs no background service and sends no notifications.

| Result | What to do |
| --- | --- |
| **pass** | The sample worked. Other titles, languages or chapters can behave differently. |
| **blocked** | The site refused a request or asked for verification. Check access in the app’s WebView. Respect rate limits. |
| **unverified** | A sample was missing or a server, network or browser problem interrupted the check. Retry later. |
| **review** | The parser may need a change. Reproduce the problem with a small test before releasing a fix. |
| **skipped** | An earlier step prevented that check. |

The most recent live and offline summaries are separate files in `build/sitecheck/`. A check of one extension has its own file, such as `live-comixweb.json`, so it preserves the last full report. Reports contain versions, status codes, counts, timings, image formats and any validated suggestions. They exclude website HTML, cookies, browsing history, media URLs and API keys. The folder is ignored by Git.

For an **unverified** network check, the summary can identify a timeout, a DNS lookup failure, a TLS error or a failed connection when the underlying library provides that detail. Other network failures are shown as **network**. The report omits the original error text because it can contain signed image links.

If the main Comix site times out, fails to connect or has a server outage during search, chapter loading or reading, the checker can test the other domains already supported by the extension. It stops on access blocks, rate limits and possible layout changes. A TLS error or a failed image check alone does not trigger a mirror check. A domain is recommended only when all five checks pass. The original failure stays in the report. To use a working domain, select it under **Comix domain** in the source settings. Your library stays in place.

When a server returns HTTP 429 or HTTP 503 with a valid `Retry-After` delay or date, the checker shows the earliest local time to try again. It remembers the longest wait in `build/sitecheck/limits/` using only a hashed domain and a numeric deadline. Starting a new check during the wait skips that domain. Both MangaDistrict editions share one wait. A rate limit never triggers a Comix mirror check. Offline tests leave live waits alone.

The first successful live sample establishes a local count for each title and chapter. Later checks flag a drop of 20% or more for review. A new release starts a separate page count. Changing a trailing slash or the text after a Comix release ID keeps the previous page count for comparison. Different translation groups with separate release IDs and different volume paths stay separate.

The checker can reuse an older page count when the original address still matches on the first successful check after updating. If the site already renamed that link, the checker starts a new comparison. A blocked request, an offline test or a shorter list cannot replace a known higher count for the same sample.

The checker also flags a change if at least 20% of the previous release links disappear, even if the total grows. It ignores reordering and changes to the text after a Comix release ID. For example, replacing two of ten releases triggers a review. The checker keeps the previous reference until the sample recovers or you reset it.

Only counts and hashes of the public sample paths and release links are kept in `build/sitecheck/counts/`. The hashes stay on this PC. If you confirm that the website deliberately changed the releases, remove that source’s count files to start a new comparison.

## What gets tested

The checker verifies each JAR against [the release inventory](../sources/releases.json) and asks the compiled package for its WebView scripts. It opens a fresh phone-sized WebKit session with a fixed, non-explicit public search. It follows only the designated title and one chapter. It checks the chapter links, cover, page list and one reader image. A missing sample stays unverified to avoid opening a different title.

The browser uses local image placeholders for layout. The live check reads up to 64 bytes from one cover and one reader image to verify their file signatures. This checks availability and format. It cannot assess visual quality, prove every image loads or verify an iPhone installation.

Both MangaDistrict packages share each document, cover and reader image request during one run. If a request fails, the second package reuses that result without contacting the same address again. A new run starts fresh, subject to any server wait. Each package’s direct parser and WebView parser read the same markup. The checker compares the creator credits and the ordered chapter links, names and translation groups. The offline host tests separately exercise edition merging, scanlator selection and migration.

## Optional repair suggestions

Only a **review** result can trigger advice. Blocks, timeouts and rate limits alone never trigger it. The checker saves the original results first. It sends fixed labels for the source, stage, problem and parser files, plus counts of known elements, chapters or pages. It excludes titles, page text, images, URLs, cookies, library data and file contents.

### OpenAI

Run `.\check.cmd --openai` in a terminal to allow **one billable request** for up to three live findings. If needed, enter a [separate API key](https://platform.openai.com/api-keys) at the hidden prompt. Press Enter to skip. Keep keys out of chat, command lines and repository files.

The checker also accepts the session variable `TACHIMANGA_OPENAI_API_KEY`. It ignores the general `OPENAI_API_KEY` and removes both variables from the environment before launching Java or WebKit. It never saves the key. Without a terminal or a dedicated key it skips advice. The `--offline` option cannot be combined with `--openai`.

The checker uses [GPT-6 Luna](https://developers.openai.com/api/docs/models/gpt-6-luna) through the [Responses API](https://developers.openai.com/api/reference/resources/responses/methods/create), with up to 600 output tokens per finding, no tools, no retries and `store: false`. API billing is separate from ChatGPT. [OpenAI’s data controls](https://developers.openai.com/api/docs/guides/your-data) describe abuse monitoring and retention.

### Local Gemma

Only `.\check.cmd --gemma` can request advice from a local Gemma 4 26B model through Ollama on `127.0.0.1:11434`. The two options are mutually exclusive. Neither provider falls back to the other.

Treat suggestions as plain text for human review. They can be wrong. The checker cannot execute a suggestion, edit source files, sign packages or publish to GitHub. A missing key, failed request or rejected response leaves the original findings and exit code intact.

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

Setup keeps the verified tools in `build/tool-cache/` so Windows can clear temporary files without breaking the checker. If a previous setup still has its tools in the temporary directory, the checker can use them until you run setup again. For a missing Java dependency, run `.\build.ps1 -MetadataOnly` and then `.\check.cmd --offline`. This preserves saved counts and signed packages.

## Command line

| Command | Scope |
| --- | --- |
| `.\check.cmd` | All live samples with AI off |
| `.\check.cmd --openai` | All live samples with optional paid advice |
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
