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

private data class ReleaseIdentity(val key: String, val author: String, val artist: String) {
    fun matches(other: ReleaseIdentity): Boolean =
        key.isNotBlank() && key == other.key && author.isNotBlank() && author == other.author &&
            artist.isNotBlank() && artist == other.artist
}

private fun creditKey(value: String): String = value.split(',', ';', '&')
    .map { matchKey(it) }.filter { it.isNotBlank() }.sorted().joinToString("|")

internal class WebSource(private val supplied: Browser? = null) : HttpSource(), ConfigurableSource {
    override val name = DISPLAY
    override val lang = "en"
    override val supportsLatest = true
    private val saved by lazy { Options(id) }
    private val releaseKeyCache = mutableMapOf<String, ReleaseIdentity>()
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
        .apply { if (operation == "series" && saved.showAliases) put("showAliases", true) }

    private suspend fun mergeReleaseKeys(items: List<SManga>): Map<String, ReleaseIdentity> = coroutineScope {
        items.map { item ->
            async {
                val cached = synchronized(releaseKeyCache) { releaseKeyCache[item.url] }
                if (cached != null) return@async item.url to cached
                val path = titlePath(item.url)
                // Cache only a complete identity. Failed or incomplete detail
                // pages stay uncached so a later search can retry them.
                val identity = if (path == null) null else runCatching {
                    val info = browser.read(baseUrl + path, request("series")).getJSONObject("info")
                    val key = info.optString("releaseKey").trim()
                    val author = creditKey(info.optString("author"))
                    val artist = creditKey(info.optString("artist"))
                    if (key.isBlank() || author.isBlank() || artist.isBlank()) null
                    else ReleaseIdentity(key, author, artist)
                }.getOrNull()
                if (identity != null) synchronized(releaseKeyCache) { releaseKeyCache[item.url] = identity }
                item.url to identity
            }
        }.awaitAll().mapNotNull { (url, identity) -> identity?.let { url to it } }.toMap()
    }

    private suspend fun mergeVariants(items: List<SManga>): List<SManga> {
        if (!saved.mergeTitles || SERIES != "series") return items
        val titleKeys = items.associateWith { variantKey(it.title) }
        val titleGroups = linkedMapOf<String, MutableList<SManga>>()
        items.forEach { item -> titleGroups.getOrPut(titleKeys.getValue(item)) { mutableListOf() }.add(item) }
        // Fetch one detail page per normalized title group. Fetching only
        // singleton cards misses an alternate name that belongs to a group
        // already represented by another card, while fetching every card is
        // needlessly slow on a full catalog page.
        val representatives = titleGroups.values.map { it.first() }
        val releaseKeys = if (representatives.size > 1) mergeReleaseKeys(representatives) else emptyMap()
        val releaseByTitle = titleGroups.mapValues { (_, group) -> releaseKeys[group.first().url] }
        val groups = mutableListOf<MutableList<SManga>>()
        for (item in items) {
            val titleKey = titleKeys.getValue(item)
            val releaseIdentity = releaseByTitle[titleKey]
            val matching = groups.filter { group ->
                group.any { other ->
                    titleKeys.getValue(other) == titleKey ||
                        releaseIdentity != null && releaseByTitle[titleKeys.getValue(other)]?.let(releaseIdentity::matches) == true
                }
            }
            if (matching.isEmpty()) groups.add(mutableListOf(item))
            else {
                val target = matching.first()
                target.add(item)
                matching.drop(1).forEach { duplicate ->
                    target.addAll(duplicate)
                    groups.remove(duplicate)
                }
            }
        }
        return groups.flatMap { group ->
            if (group.size < 2) group else {
                val mergedUrl = mergedTitleUrl(group.map { it.url }) ?: return@flatMap group
                val title = group.map { normalizedTitle(it.title) }.minBy { it.length }
                listOf(SManga.create().apply {
                    url = mergedUrl
                    this.title = title
                    thumbnail_url = group.firstOrNull { !it.thumbnail_url.isNullOrBlank() }?.thumbnail_url
                    initialized = false
                })
            }
        }
    }

    private fun chapterCount(payload: JSONObject): Int =
        payload.optJSONArray("chapterUrls")?.length() ?: payload.optJSONArray("chapters")?.length() ?: 0

    private fun chapterUrlSet(payload: JSONObject): Set<String> {
        val packed = payload.optJSONArray("chapterUrls")
        if (packed != null) return (0 until packed.length()).mapTo(hashSetOf()) { packed.getString(it) }
        val rows = payload.optJSONArray("chapters") ?: return emptySet()
        return (0 until rows.length()).mapTo(hashSetOf()) { rows.getJSONObject(it).getString("url") }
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
            val item = browser.read(baseUrl + path, request("series")).getJSONObject("info")
            return MangasPage(listOf(mapTitle(item, true)), false)
        }
        val linked = if (IS_COMIX) browseLink(raw, baseUrl, page, saved.rating) else null
        if (linked != null) return browse(page, "", FilterList(), linked = linked)
        // Never send a URL for a different source (or its query string) to search.
        if (raw.startsWith("https://", true) || raw.startsWith("http://", true)) return MangasPage(emptyList(), false)
        val term = if (saved.rank) normalizedTitle(raw) else raw
        var results = browse(page, term, filters)
        // Some Madara sites hide mature titles unless adult=1 is explicit,
        // even when the source default is All ratings. Keep normal searches
        // to one request and retry only a genuine first-page miss.
        val requestedRating = filters.filterIsInstance<Choice>()
            .firstOrNull { it.name == "Content rating" }?.value() ?: saved.rating
        if (!IS_COMIX && page == 1 && term.isNotBlank() && requestedRating == "all" &&
            results.mangas.isEmpty() && saved.rank &&
            filters.none { it.name == "Sort by" && it.state != 0 }) {
            results = browse(page, term, filters, ratingOverride = "1")
        }
        if (!saved.rank || page > 1 || term.isBlank() ||
            filters.any { it.name == "Sort by" && it.state != 0 }) return results
        val key = matchKey(term)
        if (key.isEmpty()) return results
        val (exact, others) = results.mangas.partition { matchKey(it.title) == key }
        val ranked = if (SERIES == "series" && exact.size > 1) {
            val requested = editionLabels(raw).ifEmpty { setOf(saved.edition).filter(String::isNotEmpty).toSet() }
            if (requested.isEmpty()) exact else exact.sortedBy { item ->
                val labels = editionLabels(item.title)
                when {
                    labels == requested -> 0
                    labels.containsAll(requested) -> 1
                    else -> 2
                }
            }
        } else exact
        return MangasPage(ranked + others, results.hasNextPage)
    }

    private suspend fun browse(page: Int, term: String, filters: FilterList, order: String = "",
                               linked: String? = null, ratingOverride: String? = null): MangasPage {
        val origin = baseUrl
        val rating = ratingOverride ?: saved.rating
        val url = linked ?: catalogUrl(origin, page, term, filters, rating, order)
        val options = request("catalog").put("page", page)
        val alias = if (SERIES == "webtoon" && page == 1 && term.isNotBlank() && saved.rank &&
            filters.none { it.name == "Sort by" && it.state != 0 }) matchKey(term) else ""
        if (alias.isNotEmpty()) options.put("matchAliases", true)
        var response = browser.read(url, options)
        val alternate = if (alias.isNotEmpty() && response.getJSONArray("items").length() == 0)
            alternateApostrophes(term) else null
        if (alternate != null) {
            val retry = catalogUrl(origin, page, alternate, filters, rating, order)
            response = browser.read(retry, options)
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
            alias.isNotEmpty() -> rows.sortedBy { if (hasAlias(it)) 0 else 1 }
            else -> rows
        }
        val results = mergeVariants(ordered.map { mapTitle(it, false) }.distinctBy { it.url })
        return MangasPage(results, alternate == null && results.isNotEmpty() && response.optBoolean("next"))
    }

    override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean,
                                        fetchChapters: Boolean): SMangaUpdate {
        if (!fetchChapters && !fetchDetails) return SMangaUpdate(manga, chapters)
        val mergedPaths = mergedTitlePaths(manga.url)
        val path = if (mergedPaths == null) titlePath(manga.url) else null
        if (mergedPaths == null && path == null) throw IOException("Invalid $name title address.")
        if (mergedPaths != null) return updateMergedTitle(manga, chapters, fetchDetails, fetchChapters, mergedPaths)
        val regularPath = path ?: throw IOException("Invalid $name title address.")
        val options = request("series").put("chapters", fetchChapters)
        if (IS_COMIX && fetchChapters && chapters.isNotEmpty()) options.put("savedCount", chapters.size)
        val now = System.currentTimeMillis()
        val merge = saved.merge
        val reuse = fetchChapters && saved.fast && !merge
        val stamp = if (reuse) checkedHistory(chapters, regularPath, now) else null
        if (stamp != null) {
            options.put("previous", JSONArray(chapters.take(80).map { it.url })).put("previousCount", chapters.size)
        }
        val url = baseUrl + regularPath
        var payload = browser.read(url, options)
        val cut = payload.optInt("resume")
        if (stamp != null && cut in 20 until chapters.size && cut <= 80) {
            // A re-sorted release may have moved into the new pages from
            // beyond the 80 links sent to the WebView. Drop the shortcut
            // and read once in full if a link reappears in the saved tail.
            val urls = chapterUrlSet(payload)
            if (chapters.asSequence().drop(cut).any { it.url in urls }) {
                options.remove("previous")
                options.remove("previousCount")
                payload = browser.read(url, options)
            }
        }
        val info = payload.getJSONObject("info")
        if (titlePath(info.getString("url")) != regularPath) throw IOException("Unexpected $name series change.")
        val details = if (fetchDetails) mapTitle(info, true) else manga
        if (!fetchChapters) return SMangaUpdate(details, chapters)
        val dates = ChapterDates(now, if (IS_COMIX) chapters.associateBy { it.url } else emptyMap())
        if (chapterCount(payload) == 0 && chapters.isNotEmpty())
            throw IOException("$name returned no releases for this saved title. Please retry.")
        val edition = if (saved.showEdition) editionLabel(info.getString("title")) else null
        val current = ArrayList<SChapter>(chapterCount(payload))
        forEachChapter(payload) { urlValue, nameValue, dateValue, groupValue, officialValue ->
            current += mapChapter(urlValue, nameValue, dateValue, groupValue, regularPath, dates, officialValue).apply {
                if (scanlator == null && edition != null) scanlator = edition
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
            IS_COMIX && combined.size > 20 -> markHistory(combined, if (resume == 0) now else requireNotNull(stamp))
            else -> combined
        }
        return SMangaUpdate(details, visible)
    }

    private suspend fun updateMergedTitle(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean,
                                          fetchChapters: Boolean, paths: List<String>): SMangaUpdate {
        val payloads = coroutineScope {
            paths.map { path -> async { browser.read(baseUrl + path, request("series").put("chapters", fetchChapters)) } }.awaitAll()
        }
        payloads.forEachIndexed { index, payload ->
            if (titlePath(payload.getJSONObject("info").getString("url")) != paths[index])
                throw IOException("Unexpected $name series change.")
        }
        val details = if (!fetchDetails) manga else {
            val mapped = payloads.map { mapTitle(it.getJSONObject("info"), true) }
            SManga.create().apply {
                url = manga.url
                title = manga.title
                thumbnail_url = manga.thumbnail_url ?: mapped.firstOrNull { !it.thumbnail_url.isNullOrBlank() }?.thumbnail_url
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
        val now = System.currentTimeMillis()
        val pathsAndLabels = payloads.map { payload ->
            val info = payload.getJSONObject("info")
            val path = titlePath(info.getString("url")) ?: throw IOException("Invalid $name title address.")
            Triple(path, info.getString("title"), mergedEditionLabel(info.getString("title")) ?: pathEditionLabel(path))
        }
        val fallbackEdition = when {
            pathsAndLabels.any { it.third?.startsWith("Unofficial") == true || it.third?.contains("Uncensored") == true } -> "Official"
            pathsAndLabels.any { it.third?.startsWith("Fan edition") == true } -> "Original"
            else -> null
        }
        val labels = pathsAndLabels.mapIndexed { index, (_, _, explicit) ->
            explicit ?: fallbackEdition ?: "Edition ${index + 1}"
        }.let { values ->
            val counts = values.groupingBy { it }.eachCount()
            values.mapIndexed { index, value ->
                if ((counts[value] ?: 0) > 1) "$value · Edition ${index + 1}" else value
            }
        }
        val current = payloads.flatMapIndexed { index, payload ->
            val info = payload.getJSONObject("info")
            val path = titlePath(info.getString("url")) ?: throw IOException("Invalid $name title address.")
            val edition = labels[index]
            val dates = ChapterDates(now)
            val rows = ArrayList<SChapter>(chapterCount(payload))
            forEachChapter(payload) { urlValue, nameValue, dateValue, groupValue, officialValue ->
                rows += mapChapter(urlValue, nameValue, dateValue, groupValue, path, dates, officialValue).apply {
                    scanlator = editionScanlator(scanlator, edition)
                }
            }
            rows
        }.distinctBy { it.url }
        if (current.isEmpty() && chapters.isNotEmpty()) throw IOException("$name returned no releases for this saved title. Please retry.")
        return SMangaUpdate(details, current)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val path = chapterPath(chapter.url) ?: throw IOException("Invalid $name chapter address.")
        val url = baseUrl + path
        // A saved Madara paged view can otherwise supply only the first image.
        val reader = if (SERIES == "series") "$url?style=list" else url
        val pages = browser.read(reader, request("reader")).getJSONArray("pages")
        if (pages.length() !in 1..5000) throw IOException("No complete page list on $name.")
        return (0 until pages.length()).map { number ->
            val image = imageUrl(pages.getString(number), true)
                ?: throw IOException("Unrecognized page address on page ${number + 1}.")
            Page(number, url, image)
        }
    }

    override fun getMangaUrl(manga: SManga) = baseUrl + (mergedTitlePaths(manga.url)?.firstOrNull() ?: titlePath(manga.url) ?: "/$ARCHIVE/")
    override fun getChapterUrl(chapter: SChapter) = baseUrl + chapterPath(chapter.url).orEmpty()

    @Suppress("unused")
    protected fun chapterPageParse(response: Response): SChapter {
        val path = chapterPath(response.request.url.toString()) ?: throw IOException("Invalid $name chapter.")
        return SChapter.create().apply { url = path; name = "Chapter" }
    }
}

private const val HISTORY = "comixweb.history"
private fun orderOf(list: List<SChapter>) = "${list.size}:" + list.fold(1) { hash, ch -> hash * 31 + ch.url.hashCode() }

// New releases change the order marker even on a partial refresh. Retain the
// last full scan time and leave the host's old chapter objects untouched.
private fun markHistory(list: List<SChapter>, checked: Long): List<SChapter> {
    val marker = JsonPrimitive("$checked:" + orderOf(list))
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

private fun checkedHistory(list: List<SChapter>, path: String, now: Long): Long? {
    if (list.size <= 20) return null
    val token = (list.last().memo[HISTORY] as? JsonPrimitive)?.content ?: return null
    val checked = token.substringBefore(':').toLongOrNull() ?: return null
    if (now - checked !in 0L until 86_400_000L || token.substringAfter(':') != orderOf(list)) return null
    return checked.takeIf { list.all { chapterPath(it.url, path) != null } }
}
