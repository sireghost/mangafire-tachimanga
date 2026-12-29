package eu.kanade.tachiyomi.extension.en.websource

import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.select.Evaluator
import org.jsoup.select.QueryParser
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

internal fun transport(source: WebSource, options: Options): Browser =
    if (options.webView) SiteBrowser else District(source)

/**
 * The public listing, title and chapter pages already contain all the data.
 * Reading HTML directly avoids booting a browser and loading every page twice.
 * Nothing from an unrecognized domain or a verification screen is imported.
 */
private class District(private val source: WebSource) : Browser {
    companion object {
        private val requests = Semaphore(2)
        private val reading = Semaphore(1)
        private val retryAt = AtomicLong()
    }

    // Let queued migrations see a server-specified Retry-After value before
    // making another request. A refusal must never look like an empty search.
    private fun checkRetryTime() {
        val remaining = retryAt.get() - System.currentTimeMillis()
        if (remaining <= 0) return
        val seconds = (remaining + 999) / 1000
        val wait = if (seconds == 1L) "one second" else "$seconds seconds"
        throw IOException("MangaDistrict asked readers to wait. Try again in $wait.")
    }

    private fun requireSuccess(response: Response) {
        if (response.isSuccessful) return
        if (response.code == 429 || response.code == 503) {
            val seconds = response.header("Retry-After")?.toLongOrNull()
            val next = if (seconds != null && seconds in 1..Int.MAX_VALUE.toLong())
                System.currentTimeMillis() + seconds * 1000 else response.headers.getDate("Retry-After")?.time
            if (next != null) {
                // Requests can finish out of order. An older response with
                // a shorter or expired wait must not clear an active limit.
                var previous = retryAt.get()
                while (next > previous && !retryAt.compareAndSet(previous, next)) {
                    previous = retryAt.get()
                }
                checkRetryTime()
            }
        }
        val help = when (response.code) {
            401, 403 -> "Check access in WebView. If needed, enable Use WebView in the source settings."
            404, 410 -> "This page is no longer available."
            429 -> "Too many requests. Wait before refreshing again."
            else -> "Check the website and try again later."
        }
        throw IOException("MangaDistrict returned HTTP ${response.code}. $help")
    }

    override suspend fun read(url: String, options: JSONObject): JSONObject {
        val uri = url.toHttpUrlOrNull() ?: throw IOException("Invalid MangaDistrict address.")
        if (!url.startsWith(ORIGINS.first() + "/")) throw IOException("Unexpected source host.")
        val action = options.getString("action")
        val request = Request.Builder().url(uri).headers(source.headers).build()
        return (if (action == "reader") reading else requests).withPermit {
            checkRetryTime()
            val client: OkHttpClient = source.client
            client.newCall(request).await().use { response ->
                requireSuccess(response)
                val final = response.request.url
                if (!final.isHttps || final.host != uri.host || final.port != 443 ||
                    final.username.isNotEmpty() || final.password.isNotEmpty() ||
                    final.encodedPath.trimEnd('/') != uri.encodedPath.trimEnd('/')) {
                    throw IOException("MangaDistrict redirected to an unexpected page.")
                }
                val body = response.body ?: throw IOException("MangaDistrict returned an empty page.")
                val charset = body.contentType()?.charset()?.name() ?: "UTF-8"
                val document = Jsoup.parse(body.byteStream(), charset, final.toString())
                parseDistrict(document, final.encodedPath, options)
            }
        }
    }
}

private fun Element.value(selector: String): String = selectFirst(selector)?.text().orEmpty().trim()
private fun Element.value(selector: Evaluator): String = selectFirst(selector)?.text().orEmpty().trim()
private fun Element.links(selector: String): String =
    select(selector).map { it.text().trim() }.filter { it.isNotBlank() }.distinct().joinToString(", ")
private fun Element.links(selector: Evaluator): String =
    select(selector).map { it.text().trim() }.filter { it.isNotBlank() }.distinct().joinToString(", ")

private const val DISTRICT_HOME = "https://mangadistrict.com"

// Hundreds of chapter links on a single page already have the exact HTTPS
// origin and plain ASCII slugs. Keep their path, then validate the series
// and every segment as usual. Resolve all other links against the document.
private fun Element.seriesLink(): String {
    val href = attr("href")
    val start = when {
        href.startsWith("$DISTRICT_HOME/series/") -> DISTRICT_HOME.length
        href.startsWith("/series/") -> 0
        else -> -1
    }
    if (start >= 0 && href.plainSlug(start + "/series/".length)) return href.substring(start)
    if (unsafePath(href.substringBefore('?').substringBefore('#'))) return ""
    return absUrl("href")
}

private fun String.plainSlug(start: Int): Boolean {
    for (i in start until length) when (this[i]) {
        in 'a'..'z', in 'A'..'Z', in '0'..'9', '_', '.', '/', '~', '-' -> continue
        else -> return false
    }
    return true
}

private val srcsetUrl = Regex("""[^\s,]\S*""")
private val srcsetDescriptor = Regex("""\d+w|(?:\d*\.)?\d+(?:[Ee][+-]?\d+)?x""")
private val SRCSETS = arrayOf("data-srcset", "data-lazy-srcset", "data-original-srcset", "srcset")
private val ORIGINALS = arrayOf("data-mature-static", "data-original", "data-original-src")
private val DIRECT = arrayOf("data-src", "data-lazy-src", "data-original", "data-original-src", "data-mature-static", "data-default-src")
private val pictureTypes = setOf("image/webp", "image/png", "image/jpeg", "image/jpg", "image/gif", "image/avif")
private val SMALL = arrayOf("data-default-src", "data-src", "data-lazy-src", "src", "data-original", "data-original-src", "data-mature-static")

private fun Element.asset(value: String): String? {
    val raw = value.trim()
    if (raw.isEmpty() || raw.startsWith("data:", true) || placeholder.containsMatchIn(raw)) return null
    val link = if (raw.startsWith("https://", true)) raw else baseUri().toHttpUrlOrNull()?.resolve(raw)?.toString()
    return imageUrl(link, true)
}

private fun Element.srcset(largest: Boolean): String? {
    for (field in SRCSETS) {
        val entries = attr(field).trim()
        if (entries.isEmpty()) continue
        var best: String? = null
        var size = 0.0
        // Match ResponsiveImages.js, including commas inside a URL and
        // the implicit 1x density of a candidate with no descriptor.
        var index = 0
        while (index < entries.length) {
            val token = srcsetUrl.find(entries, index) ?: break
            index = token.range.last + 1
            var address = token.value
            var value = 1.0
            if (address.endsWith(',')) {
                address = address.trimEnd(',')
            } else {
                val end = entries.indexOf(',', index).takeIf { it >= 0 } ?: entries.length
                val descriptor = entries.substring(index, end).trim()
                index = end + 1
                if (descriptor.isNotEmpty()) {
                    if (!srcsetDescriptor.matches(descriptor)) continue
                    value = descriptor.dropLast(1).toDoubleOrNull() ?: continue
                    if (!value.isFinite() || value <= 0) continue
                }
            }
            if (best != null && (if (largest) value <= size else value >= size)) continue
            best = asset(address) ?: continue
            size = value
        }
        if (best != null) return best
    }
    return null
}

// Without a viewport, only unconditional picture sources are reliable.
private fun Element.sizedImage(largest: Boolean): String? {
    val picture = parent()
    if (picture?.normalName() == "picture") {
        for (child in picture.children()) {
            if (child === this) break
            if (child.normalName() != "source") continue
            val type = child.attr("type").trim().lowercase()
            val media = child.attr("media").trim().lowercase()
            if (type.isNotEmpty() && type !in pictureTypes) continue
            if (media.isNotEmpty() && media != "all" && media != "screen") continue
            child.srcset(largest)?.let { return it }
        }
    }
    return srcset(largest)
}

// Keep explicit originals. A plain src may be the fallback preview used by
// browsers that cannot display the higher-resolution source.
private fun Element.picture(fullCover: Boolean? = null): String? {
    if (fullCover == true) {
        for (field in ORIGINALS) asset(attr(field))?.let { return it }
        sizedImage(true)?.let { return it }
    }
    for (field in if (fullCover == false) SMALL else DIRECT) asset(attr(field))?.let { return it }
    if (fullCover != true) sizedImage(fullCover != false)?.let { return it }
    return asset(attr("src"))
}

private val NON_LETTER = Regex("[^a-z]")
private val TITLE_LINK = QueryParser.parse(".post-title a[href], a.post-title[href]")
private val THUMB_LINK = QueryParser.parse(".item-thumb a[href], .tab-thumb a[href], a.item-thumb[href], a.tab-thumb[href]")
private val PHOTO = QueryParser.parse(".item-thumb img, .tab-thumb img")
private val CARD_ROWS = QueryParser.parse(".page-item-detail, .c-tabs-item__content")
private val PAGINATION = QueryParser.parse(".wp-pagenavi a[href], .pagination a[href], .nav-links a[href]")
private val PAGER = QueryParser.parse(".wp-pagenavi, .pagination, .nav-links")
private val ACTIVE_PAGE = QueryParser.parse(".current, [aria-current=page]")
private val MAIN_CONTENT = QueryParser.parse(".c-page-content, .c-tabs, .site-content, main")
private val NO_RESULTS = QueryParser.parse(".no-results, .no-result, .no-posts, .not-found")
private val ACCESS_NOTICE = QueryParser.parse("#challenge-running, #challenge-stage, form.post-password-form, .chapter-protected, .chapter-login-required")
private val SERIES_TITLE = QueryParser.parse("h1.mtp-title")
private val LEGACY_TITLE = QueryParser.parse(".post-title h1")
private val SERIES_HEADER = QueryParser.parse(".mtp-hero-grid")
private val SERIES_CREDITS = QueryParser.parse(".mtp-credits")
private val ALTERNATE_NAMES = QueryParser.parse(".mtp-alt .mtp-clamp-body")
private val CREDIT_ROWS = QueryParser.parse(".mtp-credit, .post-content_item")
private val CREDIT_LABEL = QueryParser.parse("dt, .summary-heading")
private val CREDIT_VALUE = QueryParser.parse("dd, .summary-content")
private val SUMMARY = QueryParser.parse(".mtp-summary .mtp-clamp-body, .summary__content, .description-summary")
private val META_COVER = QueryParser.parse("meta[property=og:image]")
private val DETAIL_COVER = QueryParser.parse(".mtp-cover img, .summary_image img")
private val GENRES = QueryParser.parse(".mtp-genres .mtp-chip, .genres-content a")
private val CHAPTER_LIST = QueryParser.parse("#mtp-chapters")
private val LEGACY_LIST = QueryParser.parse(".listing-chapters_wrap")
private val CHAPTER_ROWS = QueryParser.parse(".mtp-ch, .wp-manga-chapter")
private val CHAPTER_LINK = QueryParser.parse("a.mtp-ch-a[href]")
private val OTHER_LINK = QueryParser.parse("a[href]")
private val CHAPTER_TITLE = QueryParser.parse(".mtp-ch-nm")
private val CHAPTER_TIME = QueryParser.parse("time")
private val CHAPTER_DATE_LINK = QueryParser.parse(".chapter-release-date a")
private val CHAPTER_DATE_TEXT = QueryParser.parse(".chapter-release-date, time")
private val CHAPTER_GROUP = QueryParser.parse(".chapter-scanlator, .mtp-ch-group, .chapter-translator")
private val VOLUME_LIST = QueryParser.parse(".mtp-ch-list[data-count]")
private val READER_ROOT = QueryParser.parse(".reading-content")
private val READER_ID = QueryParser.parse("#reading-content")
private val READER_SLOT = QueryParser.parse(".page-break")
private val OMIT_READER = QueryParser.parse("noscript, .ads, .ad, [hidden]")
private val READER_IMAGES = QueryParser.parse(".page-break, .page-break img, img.wp-manga-chapter-img, img[id^=image-]")
private val READER_CONTENT = QueryParser.parse("img, .ads, .ad, [hidden]")
private val NOSCRIPT = QueryParser.parse("noscript")
private val SINGLE_PAGER = QueryParser.parse("#single-pager")
private val PAGER_OPTIONS = QueryParser.parse("option")
private data class ChapterData(val url: String, val name: String, val date: String, val scanlator: String)

private val placeholder = Regex("""(?i)(?:^|/)(?:blank|loading|transparent|placeholder)\.(?:png|gif|webp|svg|jpe?g|avif)(?:[?#]|$)""")
private val verification = Regex("""(?i)just a moment|security verification|attention required|checking your browser""")
private val blocked = Regex("""(?i)^(?:403|404|429|5\d\d)\b|access denied|too many requests|page not found""")

internal fun parseDistrict(document: Document, requestPath: String, options: JSONObject): JSONObject {
    val title = document.title()
    val notice = document.selectFirst(ACCESS_NOTICE)
    if (verification.containsMatchIn(title) || notice?.id() == "challenge-running" || notice?.id() == "challenge-stage")
        throw IOException("Open MangaDistrict in WebView and complete website verification before retrying.")
    if (blocked.containsMatchIn(title)) throw IOException("MangaDistrict could not serve this page. Please check the site in WebView.")
    if (notice != null)
        throw IOException("This chapter requires access on the website.")
    return when (options.getString("action")) {
        "catalog" -> catalog(document, options.optInt("page", 1), options.optBoolean("fullCovers", true))
        "series" -> series(document, requestPath, options.optBoolean("chapters"),
            options.optBoolean("fullCovers", true), options.optInt("savedCount"))
        "reader" -> reader(document)
        else -> throw IOException("Unsupported MangaDistrict operation.")
    }
}

private val noMatches = Regex("""(?i)\b(?:no (?:posts?|results?|mangas?|titles?|comics?|matches|series) (?:were |was )?(?:found|available)|nothing found|did not match|couldn.t find|no matches)\b""")
private fun catalog(doc: Document, page: Int, fullCovers: Boolean): JSONObject {
    val actual = doc.selectFirst(PAGER)?.value(ACTIVE_PAGE)?.toIntOrNull()
    if (actual != null && actual > 0 && actual != page)
        throw IOException("MangaDistrict returned page $actual instead of page $page. Refresh the catalog and try again.")
    val items = linkedMapOf<String, JSONObject>()
    for (row in doc.select(CARD_ROWS)) {
        val link = row.selectFirst(TITLE_LINK) ?: row.selectFirst(THUMB_LINK) ?: continue
        val url = link.seriesLink()
        val path = titlePath(url) ?: continue
        if (chapterPath(url) != null) continue
        val img = row.select(PHOTO).firstOrNull { it.parent()?.normalName() != "noscript" }
            ?: row.selectFirst("img")
        val title = link.text().trim().ifBlank { link.attr("title").trim() }.ifBlank { img?.attr("alt").orEmpty().trim() }
        if (title.isNotBlank()) {
            val cover = img?.picture(fullCovers).orEmpty()
            val current = items[path]
            if (current == null || preferCover(current.optString("cover"), cover, fullCovers) != current.optString("cover")) {
                items[path] = JSONObject().put("url", path)
                    .put("title", current?.optString("title").orEmpty().ifBlank { title })
                    .put("cover", cover)
            }
        }
    }
    if (items.isEmpty()) {
        val main = doc.selectFirst(MAIN_CONTENT) ?: doc.body()
        if (main.selectFirst(NO_RESULTS) == null && !noMatches.containsMatchIn(main.text()))
            throw IOException("Could not read the MangaDistrict catalog. Try the source’s WebView setting.")
    }
    val next = doc.select(PAGINATION).any {
        it.text().trim().toIntOrNull() == page + 1 || it.hasClass("nextpostslink") || it.hasClass("next")
    }
    return JSONObject().put("items", JSONArray(items.values.toList())).put("next", next && items.isNotEmpty())
}

private val countPrefix = Regex("""(?i)^(?:(?:total\s+)?(?:chapters?|releases?)|total)\s*[:：]\s*""")
private val releaseRange = Regex("""(?i)(?:showing\s+)?(?:\d+\s*(?:[-–—]|to)\s*)?\d+\s*(?:of|/)\s*(\d+)(?:\s+(?:chapters?|releases?))?""")
private val releaseLabel = Regex("""(?i)(?:chapters?|releases?)\s*\((\d+)\)""")

private fun series(doc: Document, requestPath: String, fetchChapters: Boolean, fullCovers: Boolean, savedCount: Int): JSONObject {
    val path = titlePath(requestPath) ?: throw IOException("Invalid series address.")
    val heading = doc.selectFirst(SERIES_TITLE) ?: doc.selectFirst(LEGACY_TITLE) ?: doc.selectFirst("h1")
    if (heading == null || !heading.hasText()) throw IOException("This title could not be loaded.")
    val title = heading.text().trim()
    // The title header contains the credits, poster and description on the
    // current site. Avoid traversing hundreds of chapter rows for each one.
    // Older layouts have no header container and use the whole document.
    val headerScope = heading.closest(SERIES_HEADER)
    val details = if (headerScope?.selectFirst(CREDIT_ROWS) != null) headerScope else doc
    val credits = mutableMapOf<String, String>()
    val scoped = details.selectFirst(SERIES_CREDITS)?.select(CREDIT_ROWS)
    for (row in scoped?.takeIf { it.isNotEmpty() } ?: details.select(CREDIT_ROWS)) {
        val label = row.value(CREDIT_LABEL).lowercase().replace(NON_LETTER, "")
        val name = if (label in listOf("authors", "artists", "genres")) label.dropLast(1) else label
        val field = row.selectFirst(CREDIT_VALUE) ?: continue
        credits[name] = field.links("a").ifBlank { field.text() }
    }
    val summary = details.selectFirst(SUMMARY)
    val description = summary?.select("p")?.map { it.text().trim() }?.filter { it.isNotBlank() }
        ?.joinToString("\n\n").orEmpty().ifBlank { summary?.text().orEmpty() }
    val cover = details.select(DETAIL_COVER).firstOrNull { it.parent()?.normalName() != "noscript" }?.picture(fullCovers)
        ?: imageUrl(doc.selectFirst(META_COVER)?.absUrl("content"), false).orEmpty()
    val info = JSONObject().put("url", path).put("title", title).put("cover", cover).put("description", description)
        .put("author", credits["author"].orEmpty()).put("artist", credits["artist"].orEmpty())
        .put("status", details.value(".mtp-status").ifBlank { credits["status"].orEmpty() })
        .put("genres", details.links(GENRES).ifBlank { credits["genre"].orEmpty() })
    val alternate = details.value(ALTERNATE_NAMES).ifBlank { credits["alternative"] ?: credits["alternativetitles"].orEmpty() }
    if (alternate.isNotBlank()) info.put("alternate", alternate)
    val result = JSONObject().put("info", info)
    if (!fetchChapters) return result
    val list = doc.selectFirst(CHAPTER_LIST) ?: doc.selectFirst(LEGACY_LIST) ?: doc.selectFirst(".page-content-listing")
        ?: throw IOException("No chapter section was found for this series.")
    fun incomplete(): Nothing = throw IOException("MangaDistrict returned an incomplete chapter list. Please retry.")
    if (list.attr("aria-busy") == "true") incomplete()
    val releases = linkedMapOf<String, ChapterData>()
    // Compile the recurring selectors once per document. Some series have
    // hundreds of releases and several library refreshes may run together.
    for (row in list.select(CHAPTER_ROWS)) {
        val link = row.selectFirst(CHAPTER_LINK) ?: row.selectFirst(OTHER_LINK) ?: incomplete()
        val chapter = chapterPath(link.seriesLink(), path) ?: incomplete()
        val name = link.selectFirst(CHAPTER_TITLE)?.text().orEmpty().ifBlank { link.text() }
        if (name.isBlank()) incomplete()
        val date = row.selectFirst(CHAPTER_TIME)?.attr("datetime").orEmpty()
            .ifBlank { row.selectFirst(CHAPTER_DATE_LINK)?.attr("title").orEmpty() }
            .ifBlank { row.value(CHAPTER_DATE_TEXT) }
        val scanlator = row.selectFirst(CHAPTER_GROUP)?.text().orEmpty()
        releases[chapter] = ChapterData(chapter, name, date, scanlator)
    }
    val count = list.value(".mtp-count").ifBlank { credits["chapters"].orEmpty() }
        .replace(",", "").replaceFirst(countPrefix, "")
    val header = (releaseRange.matchEntire(count) ?: releaseLabel.matchEntire(count))
        ?.groupValues?.get(1)?.toIntOrNull() ?: count.substringBefore(' ').toIntOrNull()
    val volumes = list.select(VOLUME_LIST).mapNotNull { it.attr("data-count").toIntOrNull() }
    val total = if (volumes.isEmpty()) header else maxOf(header ?: 0, volumes.sum())
    if (total != null && total > releases.size || (total == null || total == 0) && releases.size in 1 until savedCount ||
        releases.isEmpty() && total != 0 && !list.text().contains("no chapters", true)) incomplete()
    val rows = if (list.attr("data-cur") == "asc") releases.values.toList().asReversed() else releases.values.toList()
    val urls = JSONArray()
    val names = JSONArray()
    val dates = JSONArray()
    val groups = JSONArray()
    rows.forEach {
        urls.put(it.url)
        names.put(it.name)
        dates.put(it.date)
        groups.put(it.scanlator)
    }
    return result.put("chapterUrls", urls).put("chapterNames", names).put("chapterDates", dates).put("chapterGroups", groups)
}

private fun reader(doc: Document): JSONObject {
    fun active(selector: Evaluator) = doc.select(selector).firstOrNull { it.closest(OMIT_READER) == null }
    val root = active(READER_ROOT) ?: active(READER_ID)
        ?: throw IOException("No reader found. Try opening the chapter in WebView.")
    if (root.attr("aria-busy") == "true") throw IOException("MangaDistrict is still loading this chapter. Please retry.")
    val pages = JSONArray()
    for (img in root.select(READER_IMAGES)) {
        if (img.closest(OMIT_READER) != null || img.id() == "image-99999") continue
        if (img.attr("aria-busy") == "true")
            throw IOException("MangaDistrict is still loading page ${pages.length() + 1}. Please retry.")
        if (img.normalName() != "img") {
            // Jsoup parses images inside noscript. They cannot establish that
            // the visible page has loaded, especially at the end of a chapter.
            if (img.firstElementChild()?.normalName() != "img" &&
                img.select(READER_CONTENT).none { it.closest(NOSCRIPT) == null })
                throw IOException("Missing image on page ${pages.length() + 1}. Please retry.")
            continue
        }
        val number = img.id().takeIf { it.startsWith("image-") }?.removePrefix("image-")?.toIntOrNull()
        if (number == null && !img.hasClass("wp-manga-chapter-img") && img.closest(READER_SLOT) == null) continue
        val url = img.picture().orEmpty()
        if (url.contains("/assets/publication/media/image/")) continue
        if (url.isBlank()) throw IOException("Missing image on page ${pages.length() + 1}. Please retry.")
        if (number != null && number != pages.length())
            throw IOException("MangaDistrict returned an incomplete sequence of pages. Please retry.")
        pages.put(url)
    }
    if ((active(SINGLE_PAGER)?.select(PAGER_OPTIONS)?.size ?: 0) > pages.length())
        throw IOException("MangaDistrict returned a single page. Select List style in WebView and try again.")
    if (pages.length() == 0) throw IOException("This chapter has no readable pages.")
    return JSONObject().put("pages", pages)
}
