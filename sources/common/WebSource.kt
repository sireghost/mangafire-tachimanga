package eu.kanade.tachiyomi.extension.en.websource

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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Headers
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

class WebFactory : SourceFactory {
    override fun createSources(): List<Source> = listOf(WebSource())
}

internal class WebSource(private val supplied: Browser? = null) : HttpSource(), ConfigurableSource {
    override val name = DISPLAY
    override val lang = "en"
    override val supportsLatest = true
    private val saved by lazy { Options(id) }
    private val reads = InFlightRequests()
    private val continuedSearches = if (IS_COMIX) null else SearchContinuations()
    private val previews = if (MERGE_TITLES) EditionPreview() else null
    private val browser: Browser get() = supplied ?: transport(this, saved)
    override val baseUrl: String get() = if (IS_COMIX) saved.home else ORIGINS.first()
    override fun getHomeUrl(): String = if (SERIES == "webtoon") "$baseUrl/home/" else baseUrl

    override fun setupPreferenceScreen(screen: PreferenceScreen) = saved.populate(screen)
    // Tachimanga can hand the image URLs straight to its native reader when
    // the source uses HttpSource.imageRequest. Validate each URL in getPageList
    // and supply the site's normal request headers here for both reader paths.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder().apply {
        if (!IS_COMIX) set("Referer", "$baseUrl/")
    }
    override fun getFilterList() = filters(saved.rating)
    private fun request(operation: String) = JSONObject().put("action", operation).put("fullCovers", saved.fullCovers)
        .apply {
            if (operation == "series") {
                put("chapters", false)
                if (saved.showAliases) put("showAliases", true)
            }
        }

    private suspend fun readPage(url: String, options: JSONObject, history: List<SChapter> = emptyList()): JSONObject {
        val transport = browser
        val webView = SERIES != "series" || saved.webView
        suspend fun load() = reads.read(url, options, webView) { transport.read(url, options) }
        val first = load()
        return confirmChapterChange(options, first, history, { urlValue ->
            if (IS_COMIX) urlValue.comixId() ?: urlValue else urlValue.trimEnd('/')
        }) {
            val expected = titlePath(url) ?: throw IOException("Invalid $name title address.")
            if (!sameTitle(expected, titlePath(first.getJSONObject("info").getString("url"))))
                throw IOException("Unexpected $name series change.")
            load()
        }
    }

    /** Merge only exact-title candidates whose series metadata confirms the same work. */
    private suspend fun mergeExactTitles(items: List<SManga>): List<SManga> {
        if (!saved.mergeTitles || SERIES != "series") return items
        val replacements = mutableMapOf<String, SManga>()
        val absorbed = hashSetOf<String>()
        for ((key, group) in items.groupBy { exactMergeKey(it.title) }) {
            if (group.size < 2 || key.isBlank()) continue
            val address = mergedTitleUrl(group.map { it.url })
            previews?.forget(address)
            val webView = saved.webView
            val full = saved.fullCovers
            val candidates = coroutineScope {
                group.map { item -> async {
                    try {
                        val query = request("series").put("chapters", !webView).put("fullCovers", full)
                        if (webView) query.put("previewLimit", EditionPreview.MAX_CHAPTERS)
                        val page = readPage(baseUrl + item.url, query)
                        val details = mapTitle(page.optJSONObject("info") ?: return@async null, true)
                        if (details.url != item.url || exactMergeKey(details.title) != key) return@async null
                        details to page
                    } catch (_: IOException) {
                        null
                    }
                } }.awaitAll().filterNotNull()
            }
            if (candidates.size != group.size) continue
            val details = candidates.map { it.first }
            if (!mergeCreditsMatch(details)) continue
            val label = details.map { mergeNormalizedTitle(it.title) }.minBy { it.length }
            val cover = (details + group).fold<SManga, String?>(null) { best, item ->
                preferCover(best, item.thumbnail_url, full)
            }
            replacements[group.first().url] = mergedDetails(address, label, details, cover).apply {
                if (saved.showAliases) appendDistrictAliases(candidates.map { it.second.getJSONObject("info") })
            }
            previews?.remember(address, full, webView, candidates.associate { it.first.url to it.second })
            group.drop(1).mapTo(absorbed) { it.url }
        }
        // Keep the first card's position. A missing or ambiguous credit must
        // leave every unrelated and unmerged result in its original place.
        if (absorbed.isEmpty()) return items
        return items.filterNot { it.url in absorbed }.map { replacements[it.url] ?: it }
    }

    private fun mergeCreditsMatch(group: List<SManga>): Boolean {
        val authors = group.map { creditKey(it.author) }.distinct()
        if (authors.size != 1 || authors.single().isBlank()) return false
        val artists = group.map { creditKey(it.artist) }.filter(String::isNotBlank).distinct()
        return artists.size <= 1
    }

    private fun mergedDetails(address: String, label: String, group: List<SManga>, cover: String?): SManga {
        return SManga.create().apply {
            url = address
            title = label
            thumbnail_url = cover
            author = group.first().author
            artist = group.firstOrNull { creditKey(it.artist).isNotEmpty() }?.artist
            description = group.mapNotNull { it.description }.distinct().joinToString("\n\n").ifBlank { null }
            genre = group.mapNotNull { it.genre }.flatMap { it.split(", ") }
                .map(String::trim).filter(String::isNotBlank).distinct().joinToString(", ").ifBlank { null }
            status = group.map { it.status }.firstOrNull { it != SManga.UNKNOWN } ?: SManga.UNKNOWN
            initialized = true
        }
    }

    private inline fun forEachChapter(payload: JSONObject, block: (String, String, String, String, Boolean) -> Unit) {
        val urls = payload.optJSONArray("chapterUrls")
        if (urls != null) {
            val names = payload.getJSONArray("chapterNames")
            val dates = payload.getJSONArray("chapterDates")
            val groups = payload.getJSONArray("chapterGroups")
            for (index in 0 until urls.length())
                block(urls.getString(index), names.getString(index), dates.getString(index), groups.getString(index), false)
            return
        }
        val rows = payload.optJSONArray("chapters") ?: return
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            block(row.getString("url"),
                listOf(row.optString("volume").trim(), row.optString("number").trim(), row.optString("name").trim())
                    .filter(String::isNotBlank).distinct().joinToString(" – ").ifEmpty { "Chapter" },
                row.optString("date"), row.optString("scanlator"), row.optBoolean("official"))
        }
    }

    override suspend fun getPopularManga(page: Int) =
        browse(page, "", FilterList(), if (IS_COMIX) "views_30d:desc" else "views")

    override suspend fun getLatestUpdates(page: Int) =
        browse(page, "", FilterList(), if (IS_COMIX) "" else "latest")

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        val raw = query.trim()
        val path = titlePath(raw)
        if (path != null) {
            if (page != 1) return MangasPage(emptyList(), false)
            val item = readPage(baseUrl + path, request("series")).getJSONObject("info")
            if (!sameTitle(path, titlePath(item.getString("url")))) throw IOException("Unexpected $name series change.")
            val details = mapTitle(item, true).apply {
                if (SERIES == "series" && saved.showAliases) appendDistrictAliases(listOf(item))
            }
            return MangasPage(listOf(details), false)
        }
        // Never send a URL for a different source (or its query string) to search.
        if (looksLikeLink(raw)) {
            val linked = if (IS_COMIX) browseLink(raw, baseUrl, page, saved.rating, ORIGINS)
                else madaraLink(raw, baseUrl, page, saved.rating)
            return if (linked != null) browse(page, "", FilterList(), linked = linked) else MangasPage(emptyList(), false)
        }
        val rank = saved.rank
        val term = if (rank) searchTitle(raw) else raw
        val rankedSearch = rank && term.isNotBlank() && filters.none { it.name == "Sort by" && it.state != 0 }
        val key = if (rankedSearch && page == 1) matchKey(term) else ""
        // Resolve the rating once. A populated All ratings filter must not
        // overwrite the explicit rating used for a migration retry.
        val rating = filters.filterIsInstance<Choice>()
            .firstOrNull { it.name == "Content rating" }?.value() ?: saved.rating
        // A successful retry can supply the entire first page. Continue that
        // same search, including all filters, when Tachimanga requests more.
        val first = if (continuedSearches != null && rankedSearch && rating == "all")
            catalogUrl(baseUrl, 1, term, filters, rating) else null
        if (first != null && continuedSearches?.useRetry(first, page) == true)
            return browse(page, term, filters, rating = "1")
        val results = browse(page, term, filters, linked = first?.takeIf { page == 1 },
            rating = rating, queryKey = key)
        if (key.isEmpty()) return results
        val (primary, others) = results.mangas.partition { matchKey(it.title) == key }
        if (primary.isNotEmpty()) return MangasPage(rankEditions(primary, raw) + others, results.hasNextPage)
        // ToonGod already ranks aliases on nonempty cards. MangaDistrict
        // can omit an exact match while returning unrelated titles.
        if (IS_COMIX || rating != "all" || (SERIES != "series" && others.isNotEmpty())) return results
        val retry = try {
            browse(page, term, filters, rating = "1", queryKey = key)
        } catch (e: IOException) {
            if (others.isEmpty()) throw e
            return results
        }
        val (exact, extra) = retry.mangas.partition { matchKey(it.title) == key }
        val ranked = rankEditions(exact, raw)
        if (others.isEmpty()) {
            if (first != null && retry.hasNextPage) continuedSearches?.remember(first)
            return MangasPage(ranked + extra, retry.hasNextPage)
        }
        // Only add exact candidates from the supplemental search. Later
        // pages still follow the original site's pagination and order.
        if (exact.isEmpty()) return results
        return MangasPage((ranked + others).distinctBy { it.url }, results.hasNextPage)
    }

    private fun rankEditions(exact: List<SManga>, raw: String): List<SManga> {
        return if (SERIES == "series" && exact.size > 1) {
            val requested = editionLabels(raw).ifEmpty { saved.edition.split('+').filter(String::isNotEmpty).toSet() }
            if (requested.isEmpty()) exact else exact.sortedBy { item ->
                val labels = editionLabels(item.title)
                when {
                    labels == requested -> 0
                    labels.containsAll(requested) -> 1
                    else -> 2
                }
            }
        } else exact
    }

    private suspend fun browse(page: Int, term: String, filters: FilterList, order: String = "",
                               linked: String? = null, rating: String = saved.rating, queryKey: String = ""): MangasPage {
        val origin = baseUrl
        val url = linked ?: catalogUrl(origin, page, term, filters, rating, order)
        val alias = if (SERIES == "webtoon") queryKey else ""
        fun options() = request("catalog").put("page", page).apply {
            if (alias.isNotEmpty()) put("matchAliases", true)
        }
        var response = readPage(url, options())
        val alternate = if (alias.isNotEmpty() && response.getJSONArray("items").length() == 0)
            alternateApostrophes(term) else null
        if (alternate != null) {
            val retry = catalogUrl(origin, page, alternate, filters, rating, order)
            response = readPage(retry, options())
        }
        val entries = response.getJSONArray("items")
        val rows = (0 until entries.length()).map { entries.getJSONObject(it) }
        // Use alternative names already present on a ToonGod result card.
        // No per-title lookups are needed for batch migration.
        fun hasAlias(row: JSONObject): Boolean {
            val names = row.optJSONArray("aliases") ?: return false
            return (0 until names.length()).any { matchKey(names.getString(it)) == alias }
        }
        val ordered = when {
            // A retry only supplies exact first-page migration candidates.
            alternate != null -> rows.filter { matchKey(it.getString("title")) == alias || hasAlias(it) }
            alias.isNotEmpty() -> rows.partition(::hasAlias).let { (matching, rest) -> matching + rest }
            else -> rows
        }
        val results = mergeExactTitles(ordered.map { mapTitle(it, false) }.distinctBy { it.url })
        return MangasPage(results, alternate == null && results.isNotEmpty() && response.optBoolean("next"))
    }

    override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean,
                                        fetchChapters: Boolean): SMangaUpdate {
        if (!fetchChapters && !fetchDetails) return SMangaUpdate(manga, chapters)
        val mergedPaths = mergedTitlePaths(manga.url)
        if (mergedPaths != null) return updateMergedTitle(manga, chapters, fetchDetails, fetchChapters, mergedPaths)
        val regularPath = titlePath(manga.url) ?: throw IOException("Invalid $name title address.")
        val options = request("series").put("chapters", fetchChapters)
        if (fetchChapters && chapters.isNotEmpty()) options.put("savedCount", chapters.size)
        val now = System.currentTimeMillis()
        val merge = saved.merge
        val reuse = fetchChapters && saved.fast && !merge
        val labelUnknown = saved.labelUnknown
        val stamp = if (reuse) checkedHistory(chapters, regularPath, now, labelUnknown) else null
        if (stamp != null) {
            options.put("previous", JSONArray(chapters.take(80).map { it.currentChapter() })).put("previousCount", chapters.size)
        }
        val url = baseUrl + manga.currentTitle(regularPath)
        val history = if (fetchChapters && !merge) chapters else emptyList()
        var payload = readPage(url, options, history)
        val cut = payload.optInt("resume")
        if (stamp != null && cut in 20 until chapters.size && cut <= 80 &&
            overlapsHistory(payload, options.getJSONArray("previous"), chapters, cut) { it.comixId() ?: it }
        ) {
            options.remove("previous")
            options.remove("previousCount")
            payload = readPage(url, options, history)
        }
        val info = payload.getJSONObject("info")
        val returnedPath = titlePath(info.getString("url"))
        if (returnedPath == null || !sameTitle(regularPath, returnedPath)) throw IOException("Unexpected $name series change.")
        val details = if (fetchDetails) mapTitle(info, true).apply {
            if (IS_COMIX) retainComixTitle(manga, regularPath)
            if (SERIES == "series") thumbnail_url = refreshedCover(manga.thumbnail_url, thumbnail_url, saved.fullCovers)
            if (SERIES == "series" && saved.showAliases) appendDistrictAliases(listOf(info))
        } else manga
        if (!fetchChapters) return SMangaUpdate(details, chapters)
        val dates = ChapterDates(now, chapters)
        if (chapterCount(payload) == 0 && chapters.isNotEmpty())
            throw IOException("$name returned no releases for this saved title. Please retry.")
        val edition = if (saved.showEdition) editionLabel(info.getString("title")) else null
        val current = ArrayList<SChapter>(chapterCount(payload))
        val links = if (IS_COMIX) ComixLinks(regularPath, chapters) else null
        forEachChapter(payload) { urlValue, nameValue, dateValue, groupValue, officialValue ->
            current += mapChapter(urlValue, nameValue, dateValue, groupValue, returnedPath, dates, officialValue, links).apply {
                if (scanlator == null && edition != null) scanlator = edition
                if (scanlator == null && labelUnknown) scanlator = "Unknown Group"
            }
        }
        val resume = payload.optInt("resume")
        val combined = (if (resume == 0) current else {
            if (stamp == null || !options.has("previous") || resume !in 20 until chapters.size || resume > 80 || current.size < 20 ||
                current.takeLast(20).map { it.url } != chapters.subList(resume - 20, resume).map { it.url })
                throw IOException("Chapter order changed during refresh. Please retry.")
            current + chapters.drop(resume)
        }).distinctBy { it.url }
        if (IS_COMIX && payload.has("total") && payload.getInt("total") != combined.size)
            throw IOException("The release count changed during refresh. Please retry.")
        val visible = when {
            merge -> mergeReleases(combined, saved.preferOfficial)
            // A manual full scan also establishes fresh history. Re-enabling
            // fast refresh should not require a second complete download.
            IS_COMIX && combined.size > 20 -> markHistory(combined, if (resume == 0) now else requireNotNull(stamp), labelUnknown)
            else -> combined
        }
        return SMangaUpdate(details, visible)
    }

    private suspend fun updateMergedTitle(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean,
                                          fetchChapters: Boolean, paths: List<String>): SMangaUpdate {
        // Any intervening refresh consumes the preview, including a details-only read.
        val ready = previews?.take(manga.url, paths, saved.fullCovers, saved.webView,
            fetchChapters && chapters.isEmpty() && saved.mergeTitles)
        val payloads = ready ?: coroutineScope {
            paths.map { path -> async {
                val options = request("series").put("chapters", fetchChapters)
                val history = if (fetchChapters) chapters.filter { it.url.startsWith(path) } else emptyList()
                if (fetchChapters && chapters.isNotEmpty()) options.put("savedCount", history.size)
                readPage(baseUrl + path, options, history)
            } }.awaitAll()
        }
        val editions = payloads.mapIndexed { index, payload ->
            val item = mapTitle(payload.getJSONObject("info"), true)
            if (item.url != paths[index])
                throw IOException("Unexpected $name series change.")
            if (fetchChapters && chapterCount(payload) == 0 && chapters.any { it.url.startsWith(item.url) })
                throw IOException("$name returned no releases for a saved edition. Please retry.")
            item
        }
        if (editions.map { exactMergeKey(it.title) }.distinct().size != 1 || !mergeCreditsMatch(editions))
            throw IOException("The titles or credits of these editions no longer match. Check them in WebView.")
        val details = if (!fetchDetails) manga else {
            val full = saved.fullCovers
            val cover = editions.fold(imageUrl(manga.thumbnail_url, false)) { best, item ->
                preferCover(best, item.thumbnail_url, full)
            }
            mergedDetails(manga.url, manga.title, editions, cover).apply {
                if (saved.showAliases) appendDistrictAliases(payloads.map { it.getJSONObject("info") })
            }
        }
        if (!fetchChapters) return SMangaUpdate(details, chapters)
        val dates = ChapterDates(System.currentTimeMillis(), chapters)
        val labels = editions.associate { it.url to mergedEditionLabel(it.title, it.url) }
        val current = ArrayList<SChapter>(payloads.sumOf { chapterCount(it) })
        payloads.forEachIndexed { index, payload ->
            val path = paths[index]
            val label = labels.getValue(path)
            val same = paths.filter { labels[it] == label }.sorted()
            val edition = if (same.size == 1) label else "$label ${same.indexOf(path) + 1}"
            forEachChapter(payload) { urlValue, nameValue, dateValue, groupValue, officialValue ->
                current += mapChapter(urlValue, nameValue, dateValue, groupValue, path, dates, officialValue).apply {
                    scanlator = editionScanlator(scanlator, edition)
                }
            }
        }
        if (current.isEmpty() && chapters.isNotEmpty()) throw IOException("$name returned no releases for this saved title. Please retry.")
        val sorted = current.distinctBy { it.url }.sortedWith(compareByDescending<SChapter> { it.chapter_number }
            .thenByDescending { it.date_upload }.thenBy { it.url })
        return SMangaUpdate(details, sorted)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val path = chapterPath(chapter.currentChapter()) ?: throw IOException("Invalid $name chapter address.")
        val url = baseUrl + path
        // A saved Madara paged view can otherwise supply only the first image.
        val reader = if (SERIES == "series") "$url?style=list" else url
        val pages = readPage(reader, request("reader")).getJSONArray("pages")
        if (pages.length() !in 1..5000) throw IOException("No complete page list on $name.")
        return (0 until pages.length()).map { number ->
            val image = imageUrl(pages.getString(number), true)
                ?: throw IOException("Unrecognized page address on page ${number + 1}.")
            Page(number, url, image)
        }
    }

    override fun getMangaUrl(manga: SManga) = baseUrl + (titlePath(manga.url)?.let { manga.currentTitle(it) }
        ?: mergedTitlePaths(manga.url)?.firstOrNull() ?: "/$ARCHIVE/")
    override fun getChapterUrl(chapter: SChapter) = baseUrl + chapterPath(chapter.currentChapter()).orEmpty()

    @Suppress("unused")
    protected fun chapterPageParse(response: Response): SChapter {
        val path = chapterPath(response.request.url.toString()) ?: throw IOException("Invalid $name chapter.")
        return SChapter.create().apply { url = path; name = "Chapter" }
    }
}

private const val HISTORY = "comixweb.history"
private fun orderOf(list: List<SChapter>, labelUnknown: Boolean) =
    "${list.size}:" + list.fold(1) { hash, ch -> hash * 31 + ch.url.hashCode() } + if (labelUnknown) ":groups" else ""

// New releases change the order marker even on a partial refresh. Retain the
// last full scan time and leave the host's old chapter objects untouched.
private fun markHistory(list: List<SChapter>, checked: Long, labelUnknown: Boolean): List<SChapter> {
    val marker = JsonPrimitive("$checked:" + orderOf(list, labelUnknown))
    val tail = list.last()
    if (tail.memo[HISTORY] == marker) return list
    val copy = SChapter.create().apply {
        url = tail.url
        name = tail.name
        chapter_number = tail.chapter_number
        date_upload = tail.date_upload
        scanlator = tail.scanlator
        memo = JsonObject(tail.memo + (HISTORY to marker))
    }
    return list.dropLast(1) + copy
}

private fun checkedHistory(list: List<SChapter>, path: String, now: Long, labelUnknown: Boolean): Long? {
    if (list.size <= 20) return null
    val token = (list.last().memo[HISTORY] as? JsonPrimitive)?.content ?: return null
    val checked = token.substringBefore(':').toLongOrNull() ?: return null
    if (now - checked !in 0L until 86_400_000L || token.substringAfter(':') != orderOf(list, labelUnknown)) return null
    return checked.takeIf { list.all {
        chapterPath(it.url, path) != null || chapterPath(it.url) != null && sameTitle(path, it.url.substringBeforeLast('/'))
    } }
}
