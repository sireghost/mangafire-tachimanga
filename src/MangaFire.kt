package eu.kanade.tachiyomi.extension.all.mangafireweb

import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.Normalizer
import java.util.Locale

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

// Other sources sometimes append release/rating labels to the library title.
// Only remove known bracketed labels at the edges, never an arbitrary subtitle.
private const val TAG = """(?:18\s*\+|19\s*\+|r[- ]?1[89]\+?|adult|mature|explicit|nsfw|uncensored|official(?: translation)?|unofficial|manhwa|webtoon)"""
private const val LABEL = """(?:\[\s*$TAG\s*]|\(\s*$TAG\s*\))"""
private val editionLabels = Regex("""^(?:$LABEL\s*)+|(?:\s*$LABEL)+$""", RegexOption.IGNORE_CASE)
private val spaces = Regex("""[\s\p{Z}\u200B]+""")
private val separators = Regex("""[^\p{L}\p{M}\p{N}]+""")

internal fun searchTitle(query: String): String {
    val title = query.replace(spaces, " ").trim()
    return title.replace(editionLabels, "").trim().ifEmpty { title }
}

private fun matchKey(title: String): String =
    Normalizer.normalize(searchTitle(title), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(separators, "")

private val genres = linkedMapOf(
    "Any genre" to "", "Action" to "1", "Adult" to "268929", "Adventure" to "78",
    "Boys Love" to "4", "Comedy" to "5", "Crime" to "268921", "Drama" to "6",
    "Ecchi" to "7", "Fantasy" to "79", "Girls Love" to "9", "Hentai" to "268930",
    "Historical" to "268922", "Horror" to "530", "Isekai" to "13",
    "Magical Girls" to "268923", "Mature" to "268931", "Mecha" to "19",
    "Medical" to "268924", "Mystery" to "22", "Philosophical" to "268925",
    "Psychological" to "536", "Romance" to "26", "Sci-Fi" to "28",
    "Slice of Life" to "538", "Smut" to "268932", "Sports" to "34",
    "Superhero" to "268926", "Thriller" to "38", "Tragedy" to "268927",
    "Wuxia" to "268928",
)

private val types = linkedMapOf(
    "Any type" to "", "Manga" to "manga", "Manhwa" to "manhwa", "Manhua" to "manhua",
    "Other" to "other",
)

private val statuses = linkedMapOf(
    "Any status" to "", "Releasing" to "releasing", "Finished" to "finished",
    "On hiatus" to "on_hiatus", "Discontinued" to "discontinued",
    "Not yet released" to "not_yet_released",
)

private val sorts = linkedMapOf(
    "Default" to "", "Best match" to "relevance:desc", "Recently updated" to "",
    "Recently added" to "created_at:desc", "Title (A–Z)" to "title:asc",
    "Year (newest)" to "year:desc", "Highest rated" to "score:desc",
    "Rank" to "rank:asc", "Trending" to "trending:desc",
    "Most viewed this week" to "views_7d:desc", "Most viewed this month" to "views_30d:desc",
    "Most viewed all time" to "views_total:desc",
)

internal class ContentRating : Filter.Select<String>("Content rating", contentRatings.keys.toTypedArray())
internal class Genre : Filter.Select<String>("Genre", genres.keys.toTypedArray())
internal class MangaType : Filter.Select<String>("Type", types.keys.toTypedArray())
internal class ReleaseStatus : Filter.Select<String>("Status", statuses.keys.toTypedArray())
internal class Order : Filter.Select<String>("Sort by", sorts.keys.toTypedArray())
internal class YearFrom : Filter.Text("Release year from")
internal class YearTo : Filter.Text("Release year to")
internal class MinChapters : Filter.Text("Minimum chapters")
internal class MaxChapters : Filter.Text("Maximum chapters")

internal fun browseUrl(
    edition: Edition, page: Int, query: String = "", order: String = "", genre: String = "",
    contentRating: String = "", type: String = "", status: String = "",
    yearFrom: String = "", yearTo: String = "", minChapters: String = "", maxChapters: String = "",
): String {
    require(page > 0) { "Invalid catalog page" }
    val url = "$SITE/browse".toHttpUrl().newBuilder()
        .addQueryParameter("languages", edition.siteCode)
    if (query.isNotBlank()) url.addQueryParameter("keyword", query.trim())
    if (order.isNotEmpty()) url.addQueryParameter("sort", order)
    else if (query.isNotBlank()) url.addQueryParameter("sort", "relevance:desc")
    if (contentRating.isNotEmpty()) url.addQueryParameter("content_rating", contentRating)
    if (genre.isNotEmpty()) url.addQueryParameter("genres_in", genre)
    if (type.isNotEmpty()) url.addQueryParameter("types", type)
    if (status.isNotEmpty()) url.addQueryParameter("statuses", status)
    if (yearFrom.isNotBlank()) url.addQueryParameter("year_from", yearFrom.trim())
    if (yearTo.isNotBlank()) url.addQueryParameter("year_to", yearTo.trim())
    if (minChapters.isNotBlank()) url.addQueryParameter("min_chap", minChapters.trim())
    if (maxChapters.isNotBlank()) url.addQueryParameter("max_chap", maxChapters.trim())
    if (page > 1) url.addQueryParameter("page", page.toString())
    return url.build().toString()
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

    override fun setupPreferenceScreen(screen: PreferenceScreen) = settings.populate(screen)

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$baseUrl/")

    override fun getFilterList() = FilterList(
        ContentRating().apply { state = contentRatings.values.indexOf(settings.rating) },
        Genre(), MangaType(), ReleaseStatus(),
        YearFrom(), YearTo(), MinChapters(), MaxChapters(), Order(),
        // The app can retain the original installed version after local upgrades.
        Filter.Header("$name $BUILD_VERSION"),
    )

    override suspend fun getPopularManga(page: Int) =
        catalog(browseUrl(edition, page, order = "views_30d:desc", contentRating = settings.rating))

    override suspend fun getLatestUpdates(page: Int) =
        catalog(browseUrl(edition, page, contentRating = settings.rating))

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val direct = seriesPath(query.trim())
        if (direct != null) {
            if (page != 1) return MangasPage(emptyList(), false)
            val info = browser.read("$baseUrl$direct", options("series")).getJSONObject("info")
            return MangasPage(listOf(parseManga(info, true)), false)
        }
        val contentRating = filters.filterIsInstance<ContentRating>().firstOrNull()?.state
        val order = filters.filterIsInstance<Order>().firstOrNull()?.state ?: 0
        val genre = filters.filterIsInstance<Genre>().firstOrNull()?.state ?: 0
        val type = filters.filterIsInstance<MangaType>().firstOrNull()?.state ?: 0
        val status = filters.filterIsInstance<ReleaseStatus>().firstOrNull()?.state ?: 0
        val yearFrom = filters.filterIsInstance<YearFrom>().firstOrNull()?.state.orEmpty()
        val yearTo = filters.filterIsInstance<YearTo>().firstOrNull()?.state.orEmpty()
        val minChapters = filters.filterIsInstance<MinChapters>().firstOrNull()?.state.orEmpty()
        val maxChapters = filters.filterIsInstance<MaxChapters>().firstOrNull()?.state.orEmpty()
        val term = searchTitle(query)
        val rating = contentRating?.let { contentRatings.values.elementAtOrNull(it) } ?: settings.rating
        fun url(ratings: String) = browseUrl(
            edition, page, term, sorts.values.elementAtOrNull(order).orEmpty(),
            genres.values.elementAtOrNull(genre).orEmpty(),
            ratings,
            types.values.elementAtOrNull(type).orEmpty(),
            statuses.values.elementAtOrNull(status).orEmpty(),
            yearFrom, yearTo, minChapters, maxChapters,
        )
        val results = catalog(url(rating))
        // Bulk migration calls ordinary first-page search with default filters.
        // Keep custom filters, explicit ordering and pagination exactly as requested.
        if (page != 1 || term.isBlank() || rating != ALL_RATINGS || order != 0 ||
            genre != 0 || type != 0 || status != 0 || yearFrom.isNotBlank() || yearTo.isNotBlank() ||
            minChapters.isNotBlank() || maxChapters.isNotBlank()) return results
        val key = matchKey(term)
        if (key.isEmpty()) return results
        fun matches(item: SManga) = matchKey(item.title) == key
        val exact = results.mangas.filter(::matches)
        if (exact.isNotEmpty()) {
            return MangasPage(exact + results.mangas.filterNot(::matches), results.hasNextPage)
        }
        // A broad search can return thousands of loosely related titles. Try
        // just one narrower search on a miss. Never promote a fuzzy result or
        // retry refusals, timeouts, or verification pages as another request.
        if (!settings.targetedSearch) return results
        val extra = try {
            catalog(url(ADULT_RATINGS)).mangas.filter(::matches)
        } catch (e: IOException) {
            if (results.mangas.isEmpty()) throw e
            return results
        }
        if (extra.isEmpty()) return results
        return MangasPage((extra + results.mangas).distinctBy { it.url }, results.hasNextPage)
    }

    private fun options(action: String): JSONObject = JSONObject()
        .put("action", action).put("language", edition.label).put("flag", edition.flag)

    private suspend fun catalog(url: String): MangasPage {
        val data = browser.read(url, options("catalog"))
        val rows = data.getJSONArray("items")
        val entries = (0 until rows.length()).map { parseManga(rows.getJSONObject(it), false) }
        return MangasPage(entries, entries.isNotEmpty() && data.optBoolean("next"))
    }

    override suspend fun getMangaUpdate(
        manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val path = seriesPath(manga.url) ?: throw IOException("Invalid MangaFire series link.")
        val request = options("series").put("chapters", fetchChapters)
        // A metadata refresh often accompanies a chapter refresh. Both can
        // recheck the newest releases and reuse a verified, complete history.
        val now = System.currentTimeMillis()
        val selection = settings.chapters()
        if (fetchChapters) selection.applyTo(request)
        val checked = if (fetchChapters && selection.fast) {
            chapters.checkedAt(edition, path, now, selection.historyKey)
        } else null
        if (checked != null) {
            request.put("previous", JSONArray(chapters.take(80).map { it.url }))
            request.put("previousCount", chapters.size)
        }
        val result = browser.read("$baseUrl$path", request)
        val info = if (fetchDetails) parseManga(result.getJSONObject("info"), true) else manga
        if (!fetchChapters) return SMangaUpdate(info, chapters)
        val rows = result.getJSONArray("chapters")
        val dates = mutableMapOf<String, Long>()
        val fresh = (0 until rows.length()).map { parseChapter(rows.getJSONObject(it), path, dates) }
        val resume = result.optInt("resume", 0)
        val all = if (checked != null && resume in 20 until chapters.size && resume <= 80 && fresh.size >= 20 &&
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

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        if (!validChapter(chapter.url)) throw IOException("Invalid MangaFire chapter link.")
        val result = browser.read(baseUrl + chapter.url, options("reader"))
        val pages = result.getJSONArray("pages")
        if (pages.length() == 0) throw IOException("MangaFire returned no pages for this chapter.")
        return (0 until pages.length()).map { index ->
            val link = assetUrl(pages.getString(index))
                ?: throw IOException("Unrecognized page address on page ${index + 1}.")
            Page(index, baseUrl + chapter.url, link)
        }
    }

    override fun imageRequest(page: Page): Request {
        val url = assetUrl(page.imageUrl) ?: throw IOException("Invalid MangaFire image URL.")
        return Request.Builder().url(url).headers(headers).build()
    }

    override fun getMangaUrl(manga: SManga) = baseUrl + (seriesPath(manga.url) ?: "/browse")
    override fun getChapterUrl(chapter: SChapter) = baseUrl + chapter.url.takeIf { validChapter(it) }.orEmpty()

    // This compatibility method exists on Tachimanga's HttpSource only.
    @Suppress("unused")
    protected fun chapterPageParse(response: Response): SChapter {
        val path = response.request.url.encodedPath
        if (!validChapter(path)) throw IOException("This is not a MangaFire chapter.")
        return SChapter.create().apply { url = path; name = "Chapter" }
    }
}
