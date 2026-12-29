package eu.kanade.tachiyomi.extension.all.mangafireweb

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.util.Locale

private val seriesLink = Regex("""(/title/[A-Za-z0-9]+(?:-[^/?#\\]+)?)(?:/chapter/[A-Za-z0-9_-]+)?/?""")
private val chapterLink = Regex("""(/title/[A-Za-z0-9]+(?:-[^/?#\\]+)?)/chapter/[A-Za-z0-9_-]+/?""")
private val cdn = Regex("""(?:[a-z0-9-]+\.)*mfcdn\d*\.(?:nl|xyz)""")
private val placeholder = Regex("""(?i)/(?:blank|loading|transparent|placeholder)\.(?:png|gif|webp|svg|jpe?g|avif)$""")
// This is part of Tachimanga's saved title identity. Do not bump it with
// the extension version or existing entries can appear as new manga.
internal const val COVER_VARIANT = "?mf_cover=1.6.13"
private const val MERGED_PREFIX = "merged:"

internal fun seriesPath(input: String): String? {
    if (!input.startsWith("/title/") && !input.startsWith("https://", true)) return null
    val raw = input.substringBefore('?').substringBefore('#')
    if (unsafePath(raw)) return null
    val path = when {
        input.startsWith("/title/") -> raw
        input.startsWith("https://", true) -> {
            val u = input.toHttpUrlOrNull() ?: return null
            if (u.host != "mangafire.to" || u.port != 443 || u.username.isNotEmpty() || u.password.isNotEmpty()) return null
            u.encodedPath
        }
        else -> return null
    }
    return seriesLink.matchEntire(path)?.groupValues?.get(1)
}

internal fun mergedSeriesUrl(paths: List<String>): String? {
    val valid = paths.map { seriesPath(it) ?: return null }.distinct().sorted()
    return valid.takeIf { it.size >= 2 }?.joinToString("|", prefix = MERGED_PREFIX)
}

internal fun mergedSeriesPaths(input: String): List<String>? {
    if (!input.startsWith(MERGED_PREFIX)) return null
    val paths = input.removePrefix(MERGED_PREFIX).split('|')
    return paths.takeIf { it.size >= 2 && it.distinct().size == it.size && it.all { path -> seriesPath(path) == path } }
}

internal fun mangaPath(input: String): String? = seriesPath(input)?.plus(COVER_VARIANT)

internal fun editionScanlator(scanlator: String?, edition: String?): String? {
    val group = scanlator?.trim().orEmpty()
    val label = edition?.trim().orEmpty()
    if (label.isBlank()) return group.ifBlank { null }
    if (group.isBlank() || group.equals(label, true)) return label
    val base = label.substringBefore(" · ")
    if (group.equals(base, true)) return label
    if (group.startsWith("$base · ", true)) return label + group.substring(base.length)
    return "$label · $group"
}

internal fun validChapter(path: String, parent: String? = null): Boolean {
    if (unsafePath(path)) return false
    val series = chapterLink.matchEntire(path)?.groupValues?.get(1) ?: return false
    // The title ID is stable if the site changes a slug.
    return parent == null || series.substringBefore('-') == parent.substringBefore('-')
}

internal fun assetUrl(input: String?): String? {
    val url = input?.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    if (url.host != "mangafire.to" && !cdn.matches(url.host)) return null
    if (url.encodedPath == "/" || placeholder.containsMatchIn(url.encodedPath)) return null
    return url.toString()
}

internal fun mergedCover(previous: String?, editions: List<SManga>): String? {
    val saved = assetUrl(previous)
    val covers = editions.mapNotNull { it.thumbnail_url }
    // Preserve the artwork across edition reordering, using the current
    // link even when only its query changed. Keep a valid fallback on a miss.
    fun path(url: String) = url.substringBefore('?').substringBefore('#')
    val prior = saved?.let(::path)
    return covers.firstOrNull { path(it) == prior } ?: covers.firstOrNull() ?: saved
}

// Different Tachimanga releases return a JSON value or a JSON-quoted string.
internal fun readResult(raw: String?): JSONObject? {
    if (raw.isNullOrBlank() || raw == "null" || raw == "undefined") return null
    var value: Any? = JSONTokener(raw).nextValue()
    if (value is String) value = JSONTokener(value).nextValue()
    return value as? JSONObject ?: throw IOException("MangaFire did not return valid page data.")
}

internal fun parseManga(row: JSONObject, full: Boolean) = SManga.create().apply {
    url = mangaPath(row.getString("url")) ?: throw IOException("Invalid MangaFire title link.")
    title = row.getString("title").trim().ifEmpty { throw IOException("Title missing on MangaFire.") }
    thumbnail_url = assetUrl(row.optString("cover"))
    if (full) {
        author = row.optString("author").ifBlank { null }
        artist = row.optString("artist").ifBlank { null }
        description = row.optString("description").trim().ifBlank { null }
        genre = row.optString("genres").ifBlank { null }
        val badges = row.optJSONArray("badges")
        val values = mutableListOf(row.optString("status"))
        if (badges != null) for (i in 0 until badges.length()) values.add(badges.optString(i))
        status = values.firstNotNullOfOrNull {
            when (it.trim().lowercase(Locale.ROOT)) {
                "releasing", "ongoing", "publishing", "ongoing release" -> SManga.ONGOING
                "completed", "finished", "complete", "ended" -> SManga.COMPLETED
                "on hiatus", "hiatus", "paused" -> SManga.ON_HIATUS
                "cancelled", "canceled", "discontinued" -> SManga.CANCELLED
                else -> null
            }
        } ?: SManga.UNKNOWN
        initialized = true
    }
}

private val numberPattern = Regex("""\d+(?:\.\d+)?""")
internal fun parseChapter(row: JSONObject, parent: String, dates: ChapterDates, links: ChapterIdentity) = SChapter.create().apply {
    url = row.getString("url")
    if (!validChapter(url, parent)) throw IOException("MangaFire returned a chapter from a different series.")
    links.preserve(this)
    val number = row.optString("number").trim()
    val subtitle = row.optString("name").trim()
    val volume = row.optString("volume").trim()
    chapter_number = numberPattern.find(number)?.value?.toFloatOrNull() ?: -1f
    name = listOf(volume, number, subtitle).filter { it.isNotBlank() }.distinct()
        .joinToString(" – ").ifEmpty { "Chapter" }
    scanlator = if (row.optBoolean("official")) "official" else "unofficial"
    date_upload = dates.read(row.optString("date").trim(), url)
}
