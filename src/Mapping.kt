package eu.kanade.tachiyomi.extension.all.mangafireweb

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

private val seriesLink = Regex("""(/title/[A-Za-z0-9]+(?:-[^/?#\\]+)?)(?:/chapter/[A-Za-z0-9_-]+)?/?""")
private val chapterLink = Regex("""(/title/[A-Za-z0-9]+(?:-[^/?#\\]+)?)/chapter/[A-Za-z0-9_-]+/?""")
private val cdn = Regex("""(?:[a-z0-9-]+\.)*mfcdn\d*\.(?:nl|xyz)""")
internal const val COVER_VARIANT = "?mf_cover=1.6.13"
private const val MERGED_PREFIX = "merged:"

internal fun seriesPath(input: String): String? {
    val path = when {
        input.startsWith("/title/") -> input.substringBefore('?').substringBefore('#')
        input.startsWith("https://") -> {
            val u = input.toHttpUrlOrNull() ?: return null
            if (u.host != "mangafire.to" || u.port != 443 || u.username.isNotEmpty() || u.password.isNotEmpty()) return null
            u.encodedPath
        }
        else -> return null
    }
    return seriesLink.matchEntire(path)?.groupValues?.get(1)
}

internal fun mergedSeriesUrl(paths: List<String>): String? {
    val valid = paths.mapNotNull(::seriesPath).distinct()
    return valid.takeIf { it.size >= 2 }?.joinToString("|", prefix = MERGED_PREFIX)
}

internal fun mergedSeriesPaths(input: String): List<String>? {
    if (!input.startsWith(MERGED_PREFIX)) return null
    val paths = input.removePrefix(MERGED_PREFIX).split('|').mapNotNull(::seriesPath).distinct()
    return paths.takeIf { it.size >= 2 }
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
    val series = chapterLink.matchEntire(path)?.groupValues?.get(1) ?: return false
    // The title ID is stable if the site changes a slug.
    return parent == null || series.substringBefore('-') == parent.substringBefore('-')
}

internal fun assetUrl(input: String?): String? {
    val url = input?.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    if (url.host != "mangafire.to" && !cdn.matches(url.host)) return null
    return url.toString()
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
internal fun parseChapter(row: JSONObject, parent: String, dates: MutableMap<String, Long>) = SChapter.create().apply {
    url = row.getString("url")
    if (!validChapter(url, parent)) throw IOException("MangaFire returned a chapter from a different series.")
    val number = row.optString("number").trim()
    val subtitle = row.optString("name").trim()
    val volume = row.optString("volume").trim()
    chapter_number = numberPattern.find(number)?.value?.toFloatOrNull() ?: -1f
    name = listOf(volume, number, subtitle).filter { it.isNotBlank() }.distinct()
        .joinToString(" – ").ifEmpty { "Chapter" }
    scanlator = if (row.optBoolean("official")) "official" else "unofficial"
    val date = row.optString("date")
    date_upload = dates.getOrPut(date) { parseDate(date) }
}

private val elapsed = Regex("""(?i)^(\d+)\s*(sec(?:ond)?|min(?:ute)?|h(?:ou)?r|hour|day|week|month|year)s?\s+ago$""")
internal fun parseDate(text: String, now: Long = System.currentTimeMillis()): Long {
    val value = text.trim()
    if (value.isEmpty()) return 0L
    val lowered = value.lowercase(Locale.ENGLISH)
    if (lowered == "just now" || lowered == "today" || lowered == "now") return now
    val calendar = Calendar.getInstance(Locale.ENGLISH).apply { timeInMillis = now }
    if (lowered == "yesterday") {
        calendar.add(Calendar.DAY_OF_MONTH, -1)
        return calendar.timeInMillis
    }
    elapsed.matchEntire(lowered)?.let {
        val count = it.groupValues[1].toIntOrNull() ?: return 0L
        val unit = when (it.groupValues[2].take(2)) {
            "se" -> Calendar.SECOND
            "mi" -> Calendar.MINUTE
            "hr", "ho" -> Calendar.HOUR_OF_DAY
            "da" -> Calendar.DAY_OF_MONTH
            "we" -> Calendar.WEEK_OF_YEAR
            "mo" -> Calendar.MONTH
            else -> Calendar.YEAR
        }
        calendar.add(unit, -count)
        return calendar.timeInMillis
    }
    for (pattern in listOf("MMM d, yyyy", "d MMM yyyy", "yyyy-MM-dd", "MMM d")) {
        val pos = ParsePosition(0)
        val parser = SimpleDateFormat(pattern, Locale.ENGLISH).apply { isLenient = false }
        val date = parser.parse(value, pos) ?: continue
        if (pos.index != value.length) continue
        if (pattern != "MMM d") return date.time
        val year = calendar.get(Calendar.YEAR)
        calendar.time = date
        calendar.set(Calendar.YEAR, year)
        if (calendar.timeInMillis > now) calendar.add(Calendar.YEAR, -1)
        return calendar.timeInMillis
    }
    return 0L
}
