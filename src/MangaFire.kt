package eu.kanade.tachiyomi.extension.all.mangafireweb

import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.Headers
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

internal const val SITE = "https://mangafire.to"

internal enum class Edition(val code: String, val siteCode: String, val label: String, val flag: String) {
    EN("en", "en", "English", "gb"),
    ES("es", "es", "Spanish", "es"),
    LATAM("es-419", "es-la", "Spanish (LATAM)", "mx"),
    FR("fr", "fr", "French", "fr"),
    JA("ja", "ja", "Japanese", "jp"),
    PT("pt", "pt", "Portuguese", "pt"),
    BR("pt-BR", "pt-br", "Portuguese (Br)", "br"),
}

class MangaFireFactory : SourceFactory {
    override fun createSources(): List<Source> = Edition.values().map { MangaFire(it) }
}

internal const val ALL_RATINGS = "safe,suggestive,erotica,pornographic"
private const val ADULT_RATINGS = "erotica,pornographic"
internal val contentRatings = linkedMapOf(
    "All ratings" to ALL_RATINGS,
    "Safe + Suggestive" to "safe,suggestive",
    "Safe only" to "safe",
    "Suggestive only" to "suggestive",
    "Erotica (18+)" to "erotica",
    "Pornographic (18+)" to "pornographic",
    "Erotica + Pornographic (18+)" to ADULT_RATINGS,
)

private fun editionLabel(title: String): String? {
    val labels = editionLabels(title, strict = true)
    return when {
        "official" in labels && "uncensored" in labels -> "official · uncensored"
        "unofficial" in labels && "uncensored" in labels -> "unofficial · uncensored"
        "fan" in labels && "uncensored" in labels -> "fan · uncensored"
        "official" in labels -> "official"
        "unofficial" in labels -> "unofficial"
        "fan" in labels -> "fan"
        "uncensored" in labels -> "uncensored"
        else -> null
    }
}

/**
 * Give each language its own stable source ID. The default HttpSource implementation
 * derives the ID from the source name, language and version ID.
 */
internal class MangaFire(
    private val edition: Edition,
    private val browser: Browser = SiteBrowser,
) : HttpSource(), ConfigurableSource {
    override val name = "MangaFire Web"
    override val lang = edition.code
    override val baseUrl = SITE
    override val supportsLatest = true
    private val settings by lazy { SourceSettings(id) }
    private val reads = InFlightRequests()

    override fun setupPreferenceScreen(screen: PreferenceScreen) = settings.populate(screen)

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override fun getFilterList() = mangaFireFilters(settings.rating, name)

    override suspend fun getPopularManga(page: Int) =
        catalog(browseUrl(edition, page, order = "views_30d:desc", contentRating = settings.rating), page)

    override suspend fun getLatestUpdates(page: Int) =
        catalog(browseUrl(edition, page, contentRating = settings.rating), page)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val raw = query.trim()
        val direct = seriesPath(raw)
        if (direct != null) {
            if (page != 1) return MangasPage(emptyList(), false)
            val info = checkedInfo(readPage("$baseUrl$direct", options("series")), direct)
            return MangasPage(listOf(parseManga(info, true)), false)
        }
        if (looksLikeLink(raw)) {
            val linked = browseLink(raw, SITE, page, settings.rating, listOf(SITE), edition.siteCode)
            return if (linked != null) catalog(linked, page) else MangasPage(emptyList(), false)
        }
        val term = searchTitle(raw)
        val choices = SearchFilters(filters)
        val rating = choices.rating ?: settings.rating
        fun url(ratings: String) = choices.url(edition, page, term, ratings)
        var results = catalog(url(rating), page)
        if (settings.mergeTitles && page == 1 && term.isNotBlank())
            results = MangasPage(mergeTitleVariants(results.mangas, term), results.hasNextPage)
        // Bulk migration calls ordinary first-page search with default filters.
        // Keep custom filters, explicit ordering and pagination exactly as requested.
        if (page != 1 || term.isBlank() || rating != ALL_RATINGS || choices.custom) return results
        val key = matchKey(term)
        if (key.isEmpty()) return results
        fun matches(item: SManga) = matchKey(item.title) == key
        val (exact, others) = results.mangas.partition(::matches)
        if (exact.isNotEmpty()) {
            return MangasPage(exact + others, results.hasNextPage)
        }
        // A broad search can return thousands of loosely related titles. Try
        // just one narrower search on a miss. Never promote a fuzzy result or
        // retry refusals, timeouts, or verification pages as another request.
        if (!settings.targetedSearch) return results
        val extra = try {
            catalog(url(ADULT_RATINGS), page).mangas.filter(::matches)
        } catch (e: IOException) {
            if (results.mangas.isEmpty()) throw e
            return results
        }
        if (extra.isEmpty()) return results
        val targeted = if (settings.mergeTitles) mergeTitleVariants(extra, term) else extra
        return MangasPage((targeted + results.mangas).distinctBy { it.url }, results.hasNextPage)
    }

    private fun mergeTitleVariants(items: List<SManga>, term: String): List<SManga> {
        val key = exactMergeKey(term)
        if (key.isEmpty()) return items
        val variants = items.filter { exactMergeKey(it.title) == key }
        if (variants.size < 2 || variants.none { editionLabels(it.title, strict = true).isNotEmpty() }) return items
        val merged = mergedSeriesUrl(variants.map { it.url }) ?: return items
        val title = variants.map { mergeNormalizedTitle(it.title) }.minBy { it.length }
        val item = SManga.create().apply {
            url = merged
            this.title = title
            thumbnail_url = variants.firstOrNull { !it.thumbnail_url.isNullOrBlank() }?.thumbnail_url
            initialized = false
        }
        return listOf(item) + items.filterNot { it in variants }
    }

    private fun options(action: String): JSONObject = JSONObject()
        .put("action", action).put("language", edition.label).put("flag", edition.flag)
        .apply {
            if (action == "series") {
                put("chapters", false)
                if (settings.showAliases) put("showAliases", true)
            }
        }

    private suspend fun readPage(url: String, params: JSONObject, history: List<SChapter> = emptyList()): JSONObject {
        suspend fun load() = reads.read(url, params) { browser.read(url, params) }
        val first = load()
        return confirmChapterChange(params, first, history, String::releaseId) {
            checkedInfo(first, seriesPath(url) ?: throw IOException("Invalid MangaFire series link."))
            load()
        }
    }

    private suspend fun catalog(url: String, page: Int): MangasPage {
        val data = readPage(url, options("catalog").put("page", page))
        val rows = data.getJSONArray("items")
        val entries = (0 until rows.length()).map { parseManga(rows.getJSONObject(it), false) }.distinctBy { it.url }
        return MangasPage(entries, entries.isNotEmpty() && data.optBoolean("next"))
    }

    private fun checkedInfo(payload: JSONObject, path: String): JSONObject {
        val info = payload.optJSONObject("info") ?: throw IOException("MangaFire did not return series information.")
        if (seriesPath(info.optString("url"))?.substringBefore('-') != path.substringBefore('-'))
            throw IOException("MangaFire opened a different series. Check the link in WebView.")
        return info
    }

    override suspend fun getMangaUpdate(
        manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val mergedPaths = mergedSeriesPaths(manga.url)
        if (mergedPaths != null) return updateMergedTitle(manga, chapters, fetchDetails, fetchChapters, mergedPaths)
        val path = seriesPath(manga.url) ?: throw IOException("Invalid MangaFire series link.")
        val live = manga.liveSeriesPath(path)
        val request = options("series").put("chapters", fetchChapters)
        // A metadata refresh often accompanies a chapter refresh. Both can
        // recheck the newest releases and reuse a verified, complete history.
        val now = System.currentTimeMillis()
        val selection = settings.chapters()
        if (fetchChapters) {
            selection.applyTo(request)
            if (chapters.isNotEmpty()) request.put("savedCount", chapters.size)
        }
        val checked = if (fetchChapters && selection.fast) {
            chapters.checkedAt(edition, path, now, selection.historyKey)
        } else null
        if (checked != null) {
            request.put("previous", JSONArray(chapters.take(80).map { it.liveChapterPath() }))
            request.put("previousCount", chapters.size)
        }
        var result = readPage("$baseUrl$live", request, if (fetchChapters) chapters else emptyList())
        val cut = result.optInt("resume")
        if (checked != null && cut in 20 until chapters.size && cut <= 80 &&
            overlapsHistory(result, request.getJSONArray("previous"), chapters, cut, String::releaseId)
        ) {
            request.remove("previous")
            request.remove("previousCount")
            result = readPage("$baseUrl$live", request, chapters)
        }
        val metadata = checkedInfo(result, path)
        val info = if (fetchDetails) parseManga(metadata, true).apply {
            retainIdentity(manga, path)
            if (thumbnail_url == null) thumbnail_url = assetUrl(manga.thumbnail_url)
        } else manga
        if (!fetchChapters) return SMangaUpdate(info, chapters)
        val rows = result.getJSONArray("chapters")
        if (rows.length() == 0 && chapters.isNotEmpty())
            throw IOException("MangaFire returned no releases for this saved title. Please retry.")
        val dates = ChapterDates(now, chapters)
        val links = ChapterIdentity(path, chapters)
        val fresh = (0 until rows.length()).map { parseChapter(rows.getJSONObject(it), path, dates, links) }
        val resume = result.optInt("resume", 0)
        val all = if (checked != null && request.has("previous") && resume in 20 until chapters.size && resume <= 80 && fresh.size >= 20 &&
            fresh.takeLast(20).map { it.url } == chapters.subList(resume - 20, resume).map { it.url }
        ) {
            fresh + chapters.drop(resume)
        } else {
            if (resume != 0) throw IOException("Chapter order changed during refresh. Please retry.")
            fresh
        }
        val complete = all.distinctBy { it.url }
            .markComplete(edition, if (resume == 0) now else checkNotNull(checked), selection.historyKey)
        return SMangaUpdate(info, complete)
    }

    private suspend fun updateMergedTitle(
        manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean,
        paths: List<String>,
    ): SMangaUpdate {
        val saved = editionHistory(paths, chapters)
        val requested = manga.liveEditions(paths)
        val payloads = coroutineScope {
            paths.mapIndexed { index, path -> async {
                val query = options("series").put("chapters", fetchChapters)
                if (fetchChapters) query.put("savedCount", saved.getValue(path).size)
                readPage(baseUrl + requested[index], query, if (fetchChapters) saved.getValue(path) else emptyList())
            } }.awaitAll()
        }
        val live = payloads.mapIndexed { index, payload ->
            val info = checkedInfo(payload, paths[index])
            if (fetchChapters && payload.getJSONArray("chapters").length() == 0 &&
                saved.getValue(paths[index]).isNotEmpty())
                throw IOException("MangaFire returned no releases for a saved edition. Please retry.")
            seriesPath(info.getString("url")) ?: throw IOException("Invalid MangaFire series link.")
        }
        if (!independentEditions(paths, live) || !independentEditions(requested, live))
            throw IOException("MangaFire redirected one edition to another. Check the titles in WebView.")
        val details = if (!fetchDetails) manga else {
            val mapped = payloads.map { parseManga(it.getJSONObject("info"), true) }
            SManga.create().apply {
                url = manga.url
                retainEditions(manga, paths, live)
                title = manga.title
                thumbnail_url = mergedCover(manga.thumbnail_url, mapped)
                author = mapped.mapNotNull { it.author?.takeIf(String::isNotBlank) }.distinct().joinToString(", ").ifBlank { null }
                artist = mapped.mapNotNull { it.artist?.takeIf(String::isNotBlank) }.distinct().joinToString(", ").ifBlank { null }
                genre = mapped.mapNotNull { it.genre?.takeIf(String::isNotBlank) }.flatMap { it.split(", ") }
                    .map(String::trim).filter(String::isNotBlank).distinct().joinToString(", ").ifBlank { null }
                description = mapped.mapNotNull { it.description?.takeIf(String::isNotBlank) }.distinct().joinToString("\n\n").ifBlank { null }
                status = mapped.map { it.status }.firstOrNull { it != SManga.UNKNOWN } ?: SManga.UNKNOWN
                initialized = true
            }
        }
        if (!fetchChapters) return SMangaUpdate(details, chapters)
        val dates = ChapterDates(System.currentTimeMillis(), chapters)
        val current = payloads.flatMapIndexed { i, payload ->
            val info = payload.getJSONObject("info")
            val links = ChapterIdentity(paths[i], saved.getValue(paths[i]))
            val edition = editionLabel(info.getString("title"))
            val rows = payload.getJSONArray("chapters")
            (0 until rows.length()).map { index ->
                parseChapter(rows.getJSONObject(index), live[i], dates, links).apply {
                    rememberEdition(paths[i])
                    scanlator = editionScanlator(scanlator, edition)
                }
            }
        }.distinctBy { it.url }
        if (current.isEmpty() && chapters.isNotEmpty())
            throw IOException("MangaFire returned no releases for this merged title. Please retry.")
        return SMangaUpdate(details, current)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        if (!validChapter(chapter.url)) throw IOException("Invalid MangaFire chapter link.")
        val live = chapter.liveChapterPath()
        val result = readPage(baseUrl + live, options("reader").put("path", live))
        val pages = result.getJSONArray("pages")
        if (pages.length() == 0) throw IOException("MangaFire returned no pages for this chapter.")
        if (pages.length() > 5000) throw IOException("MangaFire returned an invalid page count.")
        return (0 until pages.length()).map { index ->
            val link = assetUrl(pages.getString(index))
                ?: throw IOException("Unrecognized page address on page ${index + 1}.")
            Page(index, baseUrl + live, link)
        }
    }

    override fun getMangaUrl(manga: SManga) = baseUrl + (mergedSeriesPaths(manga.url)?.let { manga.liveEditions(it).first() }
        ?: seriesPath(manga.url)?.let { manga.liveSeriesPath(it) } ?: "/browse")
    override fun getChapterUrl(chapter: SChapter) = baseUrl + if (validChapter(chapter.url)) chapter.liveChapterPath() else ""

    // This compatibility method exists on Tachimanga's HttpSource only.
    @Suppress("unused")
    protected fun chapterPageParse(response: Response): SChapter {
        val path = response.request.url.encodedPath
        if (!validChapter(path)) throw IOException("This is not a MangaFire chapter.")
        return SChapter.create().apply { url = path; name = "Chapter" }
    }
}
