package eu.kanade.tachiyomi.extension.en.websource

import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
import java.net.URI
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
                retryAt.set(next)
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

private val srcsetWidth = Regex("""^(\d+)w$""")

private fun Element.absolute(value: String): String {
    value.toHttpUrlOrNull()?.let { return it.toString() }
    val base = baseUri().takeIf { it.isNotBlank() } ?: return ""
    return runCatching { URI(base).resolve(value).toString() }.getOrDefault("")
}

private fun Element?.picture(preferFull: Boolean = true): String {
    val img = this ?: return ""
    val fields = if (preferFull) FULL_COVER_FIELDS else SMALL_COVER_FIELDS
    val direct = fields.mapNotNull { field ->
        val value = img.attr(field).trim()
        if (value.isBlank() || value.startsWith("data:", true)) return@mapNotNull null
        img.absUrl(field).takeIf { !placeholder.containsMatchIn(it) && imageUrl(it, true) != null }
    }
    val srcset = listOf("data-srcset", "srcset").flatMap { field ->
        img.attr(field).split(',').mapNotNull { candidate ->
            val parts = candidate.trim().split(Regex("\\s+"))
            val raw = parts.firstOrNull().orEmpty()
            val width = parts.drop(1).firstNotNullOfOrNull { srcsetWidth.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
                ?: 0
            if (raw.isBlank()) return@mapNotNull null
            val link = img.absolute(raw)
            link.takeIf { !placeholder.containsMatchIn(it) && imageUrl(it, true) != null }?.let { width to it }
        }
    }.sortedWith(if (preferFull) compareByDescending<Pair<Int, String>> { it.first } else compareBy { it.first })
        .map { it.second }
    return (if (preferFull) srcset + direct else direct + srcset).firstOrNull().orEmpty()
}

private fun coverQuality(url: String): Int = when {
    url.isBlank() -> 0
    url.contains("-full.", true) || url.contains("/full/", true) -> 3
    url.contains("thumbnail", true) -> 1
    else -> 2
}

// MangaDistrict exposes a complete cover in data-mature-static and a smaller
// catalog thumbnail in data-default-src. Prefer the complete image whenever
// both are present, including on title pages where og:image is thumbnail-only.
private val FULL_COVER_FIELDS = arrayOf("data-mature-static", "data-original", "data-original-src", "data-src", "data-lazy-src", "data-default-src", "src")
private val SMALL_COVER_FIELDS = arrayOf("data-default-src", "data-src", "data-lazy-src", "data-original", "data-original-src", "src", "data-mature-static")
private val NON_LETTER = Regex("[^a-z]")
private val TITLE_LINK = QueryParser.parse(".post-title a[href]")
private val PHOTO = QueryParser.parse(".item-thumb img, .tab-thumb img")
private val CARD_ROWS = QueryParser.parse(".page-item-detail, .c-tabs-item__content")
private val PAGINATION = QueryParser.parse(".wp-pagenavi a[href], .pagination a[href], .nav-links a[href]")
private val MAIN_CONTENT = QueryParser.parse(".c-page-content, .c-tabs, .site-content, main")
private val NO_RESULTS = QueryParser.parse(".no-results, .no-result, .no-posts, .not-found")
private val CREDIT_ROWS = QueryParser.parse(".mtp-credit, .post-content_item")
private val CREDIT_LABEL = QueryParser.parse("dt, .summary-heading")
private val CREDIT_VALUE = QueryParser.parse("dd, .summary-content")
private val SUMMARY = QueryParser.parse(".mtp-summary .mtp-clamp-body, .summary__content, .description-summary")
private val META_COVER = QueryParser.parse("meta[property=og:image]")
private val DETAIL_COVER = QueryParser.parse(".mtp-cover img, .summary_image img")
private val GENRES = QueryParser.parse(".mtp-genres .mtp-chip, .genres-content a")
private val CHAPTER_LIST = QueryParser.parse("#mtp-chapters, .listing-chapters_wrap, .page-content-listing")
private val CHAPTER_ROWS = QueryParser.parse(".mtp-ch, li.wp-manga-chapter")
private val CHAPTER_LINK = QueryParser.parse("a.mtp-ch-a, a[href]")
private val CHAPTER_TITLE = QueryParser.parse(".mtp-ch-nm")
private val CHAPTER_TIME = QueryParser.parse("time")
private val CHAPTER_DATE_LINK = QueryParser.parse(".chapter-release-date a")
private val CHAPTER_DATE_TEXT = QueryParser.parse(".chapter-release-date, time")
private val CHAPTER_GROUP = QueryParser.parse(".chapter-scanlator, .mtp-ch-group, .chapter-translator")
private val VOLUME_LIST = QueryParser.parse(".mtp-ch-list[data-count]")
private val READER_ROOT = QueryParser.parse(".reading-content")
private val OMIT_READER = QueryParser.parse("noscript, .ads, .ad, [hidden]")
private val READER_IMAGES = QueryParser.parse(".page-break img, img.wp-manga-chapter-img")
private val SINGLE_PAGER = QueryParser.parse("#single-pager")
private val PAGER_OPTIONS = QueryParser.parse("option")
private data class ChapterData(val url: String, val name: String, val date: String, val scanlator: String)

private val placeholder = Regex("""(?i)/(?:blank|loading|transparent|placeholder)\.(?:png|gif|webp|svg)(?:[?#]|$)""")
private val verification = Regex("""(?i)just a moment|security verification|attention required|checking your browser""")
private val blocked = Regex("""(?i)^(?:403|404|429|5\d\d)\b|access denied|too many requests|page not found""")

internal fun parseDistrict(document: Document, requestPath: String, options: JSONObject): JSONObject {
    if (verification.containsMatchIn(document.title()) || document.selectFirst("#challenge-running, #challenge-stage") != null)
        throw IOException("Open MangaDistrict in WebView and complete website verification before retrying.")
    if (blocked.containsMatchIn(document.title())) throw IOException("MangaDistrict could not serve this page. Please check the site in WebView.")
    if (document.selectFirst("form.post-password-form, .chapter-protected, .chapter-login-required") != null)
        throw IOException("This chapter requires access on the website.")
    return when (options.getString("action")) {
        "catalog" -> catalog(document, options.optInt("page", 1), options.optBoolean("fullCovers", true))
        "series" -> series(document, requestPath, options.optBoolean("chapters"), options.optBoolean("fullCovers", true))
        "reader" -> reader(document)
        else -> throw IOException("Unsupported MangaDistrict operation.")
    }
}

private val noMatches = Regex("""(?i)\b(?:no (?:posts?|results?|mangas?|titles?|comics?|matches|series) (?:were |was )?(?:found|available)|nothing found|did not match|couldn.t find|no matches)\b""")
private fun catalog(doc: Document, page: Int, fullCovers: Boolean): JSONObject {
    val items = linkedMapOf<String, JSONObject>()
    for (row in doc.select(CARD_ROWS)) {
        val link = row.selectFirst(TITLE_LINK) ?: row.selectFirst(".item-thumb a[href], .tab-thumb a[href]") ?: continue
        val url = link.absUrl("href")
        val path = titlePath(url) ?: continue
        if (chapterPath(url) != null) continue
        val img = row.select(PHOTO).firstOrNull { it.parent()?.normalName() != "noscript" }
            ?: row.selectFirst("img")
        val title = link.text().trim().ifBlank { link.attr("title").trim() }.ifBlank { img?.attr("alt").orEmpty().trim() }
        if (title.isNotBlank()) {
            val cover = img.picture(fullCovers)
            val current = items[path]
            if (current == null || coverQuality(cover) > coverQuality(current.optString("cover"))) {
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

private fun series(doc: Document, requestPath: String, fetchChapters: Boolean, fullCovers: Boolean): JSONObject {
    val path = titlePath(requestPath) ?: throw IOException("Invalid series address.")
    val title = doc.value("h1.mtp-title, .post-title h1, h1")
    if (title.isBlank()) throw IOException("This title could not be loaded.")
    val credits = mutableMapOf<String, String>()
    for (row in doc.select(CREDIT_ROWS)) {
        val label = row.value(CREDIT_LABEL).lowercase().replace(NON_LETTER, "")
        val name = if (label in listOf("authors", "artists", "genres")) label.dropLast(1) else label
        val field = row.selectFirst(CREDIT_VALUE) ?: continue
        credits[name] = field.links("a").ifBlank { field.text() }
    }
    val summary = doc.selectFirst(SUMMARY)
    val description = summary?.select("p")?.map { it.text().trim() }?.filter { it.isNotBlank() }
        ?.joinToString("\n\n").orEmpty().ifBlank { summary?.text().orEmpty() }
    val cover = doc.selectFirst(DETAIL_COVER).picture(fullCovers).ifBlank {
        doc.selectFirst(META_COVER)?.absUrl("content")?.takeIf { imageUrl(it, false) != null }.orEmpty()
    }
    val info = JSONObject().put("url", path).put("title", title).put("cover", cover).put("description", description)
        .put("author", credits["author"].orEmpty()).put("artist", credits["artist"].orEmpty())
        .put("status", doc.value(".mtp-status").ifBlank { credits["status"].orEmpty() })
        .put("genres", doc.links(GENRES).ifBlank { credits["genre"].orEmpty() })
    val result = JSONObject().put("info", info)
    if (!fetchChapters) return result
    val list = doc.selectFirst(CHAPTER_LIST)
        ?: throw IOException("No chapter section was found for this series.")
    val releases = linkedMapOf<String, ChapterData>()
    // Compile the recurring selectors once per document. Some series have
    // hundreds of releases and several library refreshes may run together.
    for (row in list.select(CHAPTER_ROWS)) {
        val link = row.selectFirst(CHAPTER_LINK) ?: continue
        val chapter = chapterPath(link.absUrl("href"), path) ?: continue
        val name = link.selectFirst(CHAPTER_TITLE)?.text().orEmpty().ifBlank { link.text() }
        if (name.isBlank()) continue
        val date = row.selectFirst(CHAPTER_TIME)?.attr("datetime").orEmpty()
            .ifBlank { row.selectFirst(CHAPTER_DATE_LINK)?.attr("title").orEmpty() }
            .ifBlank { row.value(CHAPTER_DATE_TEXT) }
        val scanlator = row.selectFirst(CHAPTER_GROUP)?.text().orEmpty()
        releases[chapter] = ChapterData(chapter, name, date, scanlator)
    }
    val header = list.value(".mtp-count").replace(",", "").toIntOrNull()
    val volumes = list.select(VOLUME_LIST).mapNotNull { it.attr("data-count").toIntOrNull() }
    val total = if (volumes.isEmpty()) header else maxOf(header ?: 0, volumes.sum())
    if (total != null && total > releases.size || releases.isEmpty() && total != 0 && !list.text().contains("no chapters", true))
        throw IOException("MangaDistrict returned an incomplete chapter list. Please retry.")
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
    val root = doc.selectFirst(READER_ROOT) ?: throw IOException("No reader found. Try opening the chapter in WebView.")
    val pages = JSONArray()
    var previous: Int? = null
    for (img in root.select(READER_IMAGES)) {
        if (img.closest(OMIT_READER) != null || img.id() == "image-99999") continue
        val url = img.picture()
        if (url.contains("/assets/publication/media/image/")) continue
        if (url.isBlank()) throw IOException("Missing image on page ${pages.length() + 1}. Please retry.")
        val number = img.id().takeIf { it.startsWith("image-") }?.removePrefix("image-")?.toIntOrNull()
        if (number != null && previous != null && number != previous + 1)
            throw IOException("MangaDistrict returned an incomplete sequence of pages. Please retry.")
        previous = number
        pages.put(url)
    }
    if ((doc.selectFirst(SINGLE_PAGER)?.select(PAGER_OPTIONS)?.size ?: 0) > pages.length())
        throw IOException("MangaDistrict returned a single page. Select List style in WebView and try again.")
    if (pages.length() == 0) throw IOException("This chapter has no readable pages.")
    return JSONObject().put("pages", pages)
}
