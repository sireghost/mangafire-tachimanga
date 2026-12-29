package eu.kanade.tachiyomi.extension.en.websource

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

// MangaDistrict chapter links can contain a volume segment between the
// series slug and the chapter slug, such as
// `/series/title/v1/chapter-10_1/`. Keep the first segment separate for
// title validation and retain every later segment as the chapter path.
private const val prefix = "/$SERIES/"
internal fun sourceHost(host: String) = "https://$host" in ORIGINS ||
    (SERIES == "webtoon" && host == "toongod.org") || (SERIES == "series" && host == "www.mangadistrict.com")

private fun sourcePath(input: String): String? {
    val raw = input.substringBefore('?').substringBefore('#')
    val relative = raw.startsWith(prefix)
    if (!relative && !raw.startsWith("https://", true)) return null
    if (unsafePath(raw)) return null
    val path = if (relative) raw else {
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        if (!sourceHost(url.host)) return null
        url.encodedPath
    }
    if (!path.startsWith(prefix) || path.length == prefix.length || "//" in path ||
        path == prefix + "page" || path.startsWith(prefix + "page/")) return null
    if (IS_COMIX) {
        val slash = path.indexOf('/', prefix.length)
        if (slash in 0 until path.lastIndex && !path[slash + 1].isDigit()) return null
    }
    return path
}
internal fun titlePath(input: String): String? {
    val path = sourcePath(input) ?: return null
    val slash = path.indexOf('/', prefix.length)
    if (slash < 0) return if (IS_COMIX) path else "$path/"
    return path.substring(0, if (IS_COMIX) slash else slash + 1)
}

// New entries use a stable order even if the site changes the order of its
// cards. Retain the original URL and WebView target when reading older saves.
internal fun mergedTitleUrl(paths: List<String>): String = paths.sortedBy { it.trimEnd('/') }
    .joinToString("|", prefix = "merged:")
internal fun mergedTitlePaths(input: String): List<String>? {
    if (!MERGE_TITLES || !input.startsWith("merged:")) return null
    val paths = input.removePrefix("merged:").split('|')
    if (paths.size < 2 || paths.distinct().size != paths.size || paths.any { titlePath(it) != it }) return null
    return paths
}
internal fun chapterPath(input: String, parent: String? = null): String? {
    val path = sourcePath(input) ?: return null
    val slash = path.indexOf('/', prefix.length)
    if (slash !in 0 until path.lastIndex) return null
    if (parent != null) {
        val boundary = if (parent.endsWith('/')) parent.lastIndex else parent.length
        if (slash != boundary || !path.startsWith(parent)) return null
    }
    return if (IS_COMIX) path.removeSuffix("/") else if (path.endsWith('/')) path else "$path/"
}

private val comixImageHost = Regex("""[a-z0-9-]+\.[a-z0-9-]+\.site""")
private val coverPlaceholder = Regex("""(?i)/(?:blank|loading|transparent|placeholder)\.(?:png|gif|webp|svg|jpe?g|avif)$""")
internal fun imageUrl(value: String?, page: Boolean): String? {
    val url = value?.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.encodedPath == "/") return null
    if (!page && coverPlaceholder.containsMatchIn(url.encodedPath)) return null
    val host = url.host
    fun under(domain: String) = host == domain || host.endsWith(".$domain")
    val valid = when (SERIES) {
        "series" -> under("mangadistrict.com")
        "webtoon" -> under("toongod.org") || under("tngcdn.com")
        // Comix rotates reader image hosts. Its actual pages are emitted by the
        // site's reader image elements and use a separate path from its covers.
        "title" -> if (page) comixImageHost.matches(host) && url.encodedPath.startsWith("/hi/") &&
            url.encodedPath.length > 4 else "https://$host" in ORIGINS && url.encodedPath.startsWith("/images/covers/")
        else -> false
    }
    return if (valid) url.toString() else null
}

private fun coverPath(url: String) = url.substringBefore('?').substringBefore('#')
private fun artwork(url: String) = coverPath(url).replace("-full.", ".")

private fun coverQuality(url: String): Int {
    val path = coverPath(url)
    return when {
        path.contains("-full.", true) || path.contains("/full/", true) -> 3
        path.contains("/thumbnail/", true) -> 1
        else -> 2
    }
}

internal fun preferCover(first: String?, other: String?, full: Boolean): String? {
    if (first.isNullOrBlank()) return other
    if (other.isNullOrBlank()) return first
    val diff = coverQuality(other) - coverQuality(first)
    val improve = if (full) diff > 0 else diff < 0
    return if (improve) other else first
}

// Only keep a saved link if the source still accepts its host. A missing
// poster can be temporary. Prefer fresh links when a site changes its query.
internal fun refreshedCover(previous: String?, current: String?, full: Boolean): String? {
    val old = imageUrl(previous, false) ?: return current
    if (current.isNullOrBlank()) return old
    if (SERIES != "series" || artwork(old) != artwork(current)) return current
    if ('?' in old && old.substringAfter('?') != current.substringAfter('?', "")) return current
    // A MangaDistrict detail page can repeat only the smaller variant.
    return preferCover(current, old, full)
}

internal fun mergedCover(previous: String?, editions: List<SManga>, full: Boolean): String? {
    // Break ties in favor of the existing artwork when it is still offered.
    // The old URL must not outvote a replacement from the current editions.
    val covers = editions.mapNotNull { it.thumbnail_url }
    val prior = previous?.let(::artwork)
    val matching = covers.firstOrNull { artwork(it) == prior }
    val best = covers.fold(matching) { selected, cover -> preferCover(selected, cover, full) }
    return refreshedCover(previous, best, full)
}

internal fun mapTitle(item: JSONObject, full: Boolean) = SManga.create().apply {
    url = titlePath(item.getString("url")) ?: throw IOException("Unrecognized series address.")
    title = item.getString("title").trim().ifBlank { throw IOException("Missing series title.") }
    thumbnail_url = imageUrl(item.optString("cover"), false)
    if (full) {
        author = item.optString("author").trim().ifBlank { null }
        artist = item.optString("artist").trim().ifBlank { null }
        description = item.optString("description").trim().ifBlank { null }
        genre = item.optString("genres").trim().ifBlank { null }
        status = when (item.optString("status").lowercase(Locale.ROOT).replace(statusPunctuation, "")) {
            "ongoing", "releasing", "publishing" -> SManga.ONGOING
            "complete", "completed", "finished", "end", "ended" ->
                if (IS_COMIX && item.optBoolean("incomplete")) SManga.PUBLISHING_FINISHED else SManga.COMPLETED
            "hiatus", "onhiatus", "onhold", "paused" -> SManga.ON_HIATUS
            "canceled", "cancelled", "discontinued" -> SManga.CANCELLED
            else -> SManga.UNKNOWN
        }
        initialized = true
    }
}

// District lists names separated by centered dots. They are display data,
// never a reason to join titles with different names or creators.
internal fun SManga.appendDistrictAliases(items: List<JSONObject>) {
    val seen = (items.map { it.optString("title") } + title + listOf("", "n/a", "none", "-", "–", "—"))
        .mapTo(hashSetOf()) { it.trim().lowercase(Locale.ROOT) }
    val names = items.flatMap { it.optString("alternate").split(" · ") }.map(String::trim)
        .filter { seen.add(it.lowercase(Locale.ROOT)) }
    if (names.isEmpty()) return
    val extra = "Alternative titles\n" + names.joinToString("\n")
    description = description?.takeIf(String::isNotBlank)?.plus("\n\n" + extra) ?: extra
}

private val chapterNumber = Regex("""(?i)(?:^|\bch(?:apter)?\.?\s*#?\s*)(\d+(?:\.\d+)?)""")
private val special = Regex("""(?i)\b(?:bonus|extra|special|side story|epilogue|prologue|part\s*\d+|one[- ]?shot)\b""")
private val statusPunctuation = Regex("""[-_ ]""")
internal fun mapChapter(urlValue: String, nameValue: String, dateValue: String, groupValue: String,
                        parent: String, dates: ChapterDates, officialValue: Boolean = false,
                        links: ComixLinks? = null) = SChapter.create().apply {
    url = chapterPath(urlValue, parent) ?: throw IOException("Chapter did not belong to this title.")
    links?.preserve(this)
    val number = nameValue.trim()
    name = number.ifBlank { "Chapter" }
    chapter_number = chapterNumber.find(number.ifBlank { name })?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
    val group = groupValue.trim()
    scanlator = when {
        officialValue && !group.equals("Official", true) ->
            if (group.isBlank()) "Official" else "Official · $group"
        else -> group.ifBlank { null }
    }
    date_upload = dates.read(dateValue.trim(), url)
}

internal fun mapChapter(row: JSONObject, parent: String, dates: ChapterDates) = mapChapter(
    row.getString("url"),
    listOf(row.optString("volume").trim(), row.optString("number").trim(), row.optString("name").trim())
        .filter(String::isNotBlank).distinct().joinToString(" – ").ifEmpty { "Chapter" },
    row.optString("date"),
    row.optString("scanlator"),
    parent,
    dates,
    row.optBoolean("official"),
)

internal fun mergeReleases(releases: List<SChapter>, preferOfficial: Boolean): List<SChapter> {
    val groups = linkedMapOf<String, SChapter>()
    fun official(row: SChapter) = row.scanlator == "Official" || row.scanlator.orEmpty().startsWith("Official · ")
    // Two groups can label the same release "Vol.1 – Ch.7" and "Ch.7".
    // When multiple volumes restart numbering, keep unspecified rows separate.
    val volumes = mutableMapOf<Float, MutableSet<String>>()
    val prefixes = releases.map { chapter ->
        if (chapter.chapter_number < 0 || special.containsMatchIn(chapter.name)) return@map null
        val number = chapterNumber.find(chapter.name) ?: return@map null
        val prefix = chapter.name.take(number.range.first).trim().trimEnd('–').trim()
        if (prefix.isNotBlank()) volumes.getOrPut(chapter.chapter_number) { mutableSetOf() }.add(prefix)
        prefix
    }
    for ((index, chapter) in releases.withIndex()) {
        val prefix = prefixes[index]
        val number = chapter.chapter_number
        val key = when {
            prefix == null -> chapter.url
            (volumes[number]?.size ?: 0) > 1 -> "$prefix:$number"
            else -> ":$number"
        }
        val previous = groups[key]
        if (previous == null || preferOfficial && official(chapter) && !official(previous)) groups[key] = chapter
    }
    return groups.values.toList()
}
