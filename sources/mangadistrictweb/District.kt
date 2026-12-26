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
private fun Element.links(selector: String): String =
    select(selector).map { it.text().trim() }.filter { it.isNotBlank() }.distinct().joinToString(", ")

private fun Element?.picture(): String {
    val img = this ?: return ""
    for (field in listOf("data-src", "data-lazy-src", "data-original", "data-original-src", "data-default-src", "src")) {
        val value = img.attr(field).trim()
        if (value.isBlank() || value.startsWith("data:", true)) continue
        val link = img.absUrl(field)
        if (!placeholder.containsMatchIn(link) && imageUrl(link, true) != null) return link
    }
    return ""
}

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
        "catalog" -> catalog(document, options.optInt("page", 1))
        "series" -> series(document, requestPath, options.optBoolean("chapters"))
        "reader" -> reader(document)
        else -> throw IOException("Unsupported MangaDistrict operation.")
    }
}

private val noMatches = Regex("""(?i)\b(?:no (?:posts?|results?|mangas?|titles?|comics?|matches|series) (?:were |was )?(?:found|available)|nothing found|did not match|couldn.t find|no matches)\b""")
private fun catalog(doc: Document, page: Int): JSONObject {
    val items = linkedMapOf<String, JSONObject>()
    val titleLink = QueryParser.parse(".post-title a[href]")
    val photo = QueryParser.parse(".item-thumb img, .tab-thumb img")
    for (row in doc.select(".page-item-detail, .c-tabs-item__content")) {
        val link = row.selectFirst(titleLink) ?: row.selectFirst(".item-thumb a[href], .tab-thumb a[href]") ?: continue
        val url = link.absUrl("href")
        val path = titlePath(url) ?: continue
        if (chapterPath(url) != null) continue
        val img = row.select(photo).firstOrNull { it.parent()?.normalName() != "noscript" }
            ?: row.selectFirst("img")
        val title = link.text().trim().ifBlank { link.attr("title").trim() }.ifBlank { img?.attr("alt").orEmpty().trim() }
        if (title.isNotBlank() && items[path]?.optString("cover").isNullOrEmpty())
            items[path] = JSONObject().put("url", path).put("title", title).put("cover", img.picture())
    }
    if (items.isEmpty()) {
        val main = doc.selectFirst(".c-page-content, .c-tabs, .site-content, main") ?: doc.body()
        if (main.selectFirst(".no-results, .no-result, .no-posts, .not-found") == null && !noMatches.containsMatchIn(main.text()))
            throw IOException("Could not read the MangaDistrict catalog. Try the source’s WebView setting.")
    }
    val next = doc.select(".wp-pagenavi a[href], .pagination a[href], .nav-links a[href]").any {
        it.text().trim().toIntOrNull() == page + 1 || it.hasClass("nextpostslink") || it.hasClass("next")
    }
    return JSONObject().put("items", JSONArray(items.values.toList())).put("next", next && items.isNotEmpty())
}

private fun series(doc: Document, requestPath: String, fetchChapters: Boolean): JSONObject {
    val path = titlePath(requestPath) ?: throw IOException("Invalid series address.")
    val title = doc.value("h1.mtp-title, .post-title h1, h1")
    if (title.isBlank()) throw IOException("This title could not be loaded.")
    val credits = mutableMapOf<String, String>()
    for (row in doc.select(".mtp-credit, .post-content_item")) {
        val label = row.value("dt, .summary-heading").lowercase().replace(Regex("[^a-z]"), "")
        val name = if (label in listOf("authors", "artists", "genres")) label.dropLast(1) else label
        val field = row.selectFirst("dd, .summary-content") ?: continue
        credits[name] = field.links("a").ifBlank { field.text() }
    }
    val summary = doc.selectFirst(".mtp-summary .mtp-clamp-body, .summary__content, .description-summary")
    val description = summary?.select("p")?.map { it.text().trim() }?.filter { it.isNotBlank() }
        ?.joinToString("\n\n").orEmpty().ifBlank { summary?.text().orEmpty() }
    val cover = doc.selectFirst("meta[property=og:image]")?.absUrl("content")?.takeIf { imageUrl(it, false) != null }
        ?: doc.selectFirst(".mtp-cover img, .summary_image img").picture()
    val info = JSONObject().put("url", path).put("title", title).put("cover", cover).put("description", description)
        .put("author", credits["author"].orEmpty()).put("artist", credits["artist"].orEmpty())
        .put("status", doc.value(".mtp-status").ifBlank { credits["status"].orEmpty() })
        .put("genres", doc.links(".mtp-genres .mtp-chip, .genres-content a").ifBlank { credits["genre"].orEmpty() })
    val result = JSONObject().put("info", info)
    if (!fetchChapters) return result
    val list = doc.selectFirst("#mtp-chapters, .listing-chapters_wrap, .page-content-listing")
        ?: throw IOException("No chapter section was found for this series.")
    val releases = linkedMapOf<String, JSONObject>()
    // Compile the recurring selectors once per document. Some series have
    // hundreds of releases and several library refreshes may run together.
    val chapterLink = QueryParser.parse("a.mtp-ch-a, a[href]")
    val chapterTitle = QueryParser.parse(".mtp-ch-nm")
    val time = QueryParser.parse("time")
    val group = QueryParser.parse(".chapter-scanlator, .mtp-ch-group, .chapter-translator")
    for (row in list.select(".mtp-ch, li.wp-manga-chapter")) {
        val link = row.selectFirst(chapterLink) ?: continue
        val chapter = chapterPath(link.absUrl("href"), path) ?: continue
        val name = link.selectFirst(chapterTitle)?.text().orEmpty().ifBlank { link.text() }
        if (name.isBlank()) continue
        val date = row.selectFirst(time)?.attr("datetime").orEmpty()
            .ifBlank { row.selectFirst(".chapter-release-date a")?.attr("title").orEmpty() }
            .ifBlank { row.value(".chapter-release-date, time") }
        val scanlator = row.selectFirst(group)?.text().orEmpty()
        releases[chapter] = JSONObject().put("url", chapter).put("name", name).put("date", date).put("scanlator", scanlator)
    }
    val header = list.value(".mtp-count").replace(",", "").toIntOrNull()
    val volumes = list.select(".mtp-ch-list[data-count]").mapNotNull { it.attr("data-count").toIntOrNull() }
    val total = if (volumes.isEmpty()) header else maxOf(header ?: 0, volumes.sum())
    if (total != null && total > releases.size || releases.isEmpty() && total != 0 && !list.text().contains("no chapters", true))
        throw IOException("MangaDistrict returned an incomplete chapter list. Please retry.")
    val rows = releases.values.toList()
    return result.put("chapters", JSONArray(if (list.attr("data-cur") == "asc") rows.reversed() else rows))
}

private fun reader(doc: Document): JSONObject {
    val root = doc.selectFirst(".reading-content") ?: throw IOException("No reader found. Try opening the chapter in WebView.")
    val pages = JSONArray()
    val omit = QueryParser.parse("noscript, .ads, .ad, [hidden]")
    var previous: Int? = null
    for (img in root.select(".page-break img, img.wp-manga-chapter-img")) {
        if (img.closest(omit) != null || img.id() == "image-99999") continue
        val url = img.picture()
        if (url.contains("/assets/publication/media/image/")) continue
        if (url.isBlank()) throw IOException("Missing image on page ${pages.length() + 1}. Please retry.")
        val number = img.id().takeIf { it.startsWith("image-") }?.removePrefix("image-")?.toIntOrNull()
        if (number != null && previous != null && number != previous + 1)
            throw IOException("MangaDistrict returned an incomplete sequence of pages. Please retry.")
        previous = number
        pages.put(url)
    }
    if ((doc.selectFirst("#single-pager")?.select("option")?.size ?: 0) > pages.length())
        throw IOException("MangaDistrict returned a single page. Select List style in WebView and try again.")
    if (pages.length() == 0) throw IOException("This chapter has no readable pages.")
    return JSONObject().put("pages", pages)
}
