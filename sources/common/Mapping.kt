package eu.kanade.tachiyomi.extension.en.websource

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

// MangaDistrict chapter links can contain a volume segment between the
// series slug and the chapter slug, such as
// `/series/title/v1/chapter-10_1/`. Keep the first segment separate for
// title validation and retain every later segment as the chapter path.
private val route = Regex("""/$SERIES/([^/\\?#]+)(?:/([^\\?#]*[^/\\?#]))?/?""")
private const val MERGED_PREFIX = "merged:"
private val invalid = Regex("""(?i)%2f|%5c|%2e|[\x00-\x20\\]""")
private fun segments(input: String): List<String>? {
    val raw = input.substringBefore('?').substringBefore('#')
    if (invalid.containsMatchIn(raw) || raw.split('/').any { it == ".." || it == "." }) return null
    val path = if (raw.startsWith("/$SERIES/")) raw else {
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        if ("https://${url.host}" !in ORIGINS &&
            !(SERIES == "webtoon" && url.host == "toongod.org") &&
            !(SERIES == "series" && url.host == "www.mangadistrict.com")) return null
        url.encodedPath
    }
    val parts = route.matchEntire(path)?.groupValues ?: return null
    if (parts[1] == "page") return null
    if (IS_COMIX && parts[2].isNotEmpty() && !parts[2].first().isDigit()) return null
    return parts
}
internal fun titlePath(input: String): String? {
    val parts = segments(input) ?: return null
    return "/$SERIES/${parts[1]}" + if (IS_COMIX) "" else "/"
}

internal fun mergedTitleUrl(paths: List<String>): String? {
    val valid = paths.mapNotNull { titlePath(it) }.distinct()
    return valid.takeIf { it.size >= 2 }?.joinToString("|", prefix = MERGED_PREFIX)
}

internal fun mergedTitlePaths(input: String): List<String>? {
    if (!input.startsWith(MERGED_PREFIX)) return null
    val values = input.removePrefix(MERGED_PREFIX).split('|').mapNotNull { titlePath(it) }.distinct()
    return values.takeIf { it.size >= 2 }
}
internal fun chapterPath(input: String, parent: String? = null): String? {
    val parts = segments(input) ?: return null
    if (parts[2].isEmpty()) return null
    val path = "/$SERIES/${parts[1]}/"
    if (parent != null && path != parent.trimEnd('/') + "/") return null
    return path + parts[2] + if (IS_COMIX) "" else "/"
}

private val comixImageHost = Regex("""[a-z0-9-]+\.[a-z0-9-]+\.site""")
internal fun imageUrl(value: String?, page: Boolean): String? {
    val url = value?.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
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
            "complete", "completed", "finished", "end", "ended" -> SManga.COMPLETED
            "hiatus", "onhiatus", "onhold", "paused" -> SManga.ON_HIATUS
            "canceled", "cancelled", "discontinued" -> SManga.CANCELLED
            else -> SManga.UNKNOWN
        }
        initialized = true
    }
}

private val chapterNumber = Regex("""(?i)(?:^|\bch(?:apter)?\.?\s*#?\s*)(\d+(?:\.\d+)?)""")
private val special = Regex("""(?i)\b(?:bonus|extra|special|side story|epilogue|prologue|part\s*\d+|one[- ]?shot)\b""")
private val statusPunctuation = Regex("""[-_ ]""")
internal fun mapChapter(urlValue: String, nameValue: String, dateValue: String, groupValue: String,
                        parent: String, dates: ChapterDates, officialValue: Boolean = false) = SChapter.create().apply {
    url = chapterPath(urlValue, parent) ?: throw IOException("Chapter did not belong to this title.")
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

/** Keep the edition selectable while retaining a site's chapter group. */
internal fun editionScanlator(scanlator: String?, edition: String?): String? {
    val group = scanlator?.trim().orEmpty()
    val label = edition?.trim().orEmpty()
    if (label.isBlank()) return group.ifBlank { null }
    if (group.isBlank()) return label
    val base = label.substringBefore(" · ")
    if (group.equals(label, true)) return group
    if (group.equals(base, true)) return label
    if (group.startsWith("$base · ", true)) return label + group.substring(base.length)
    return "$label · $group"
}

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

private val ago = Regex("""(?i)^(\d+)\s*(s|sec(?:ond)?|m|min(?:ute)?|h|hr|hour|d|day|w|wk|week|mo|month|y|yr|year)s?\s+ago$""")
private val isoDay = Regex("""\d{4}-\d\d-\d\d""")
private val dateFormats = listOf("MMM d, yyyy", "MMMM d, yyyy", "d MMM yyyy", "MMM d")

// Keep mutable formatters local to a single chapter update. All relative dates
// in that update use the same reference time, even across a month boundary.
internal class ChapterDates(private val now: Long, private val previous: Map<String, SChapter> = emptyMap()) {
    private val cache = mutableMapOf<String, Long>()
    private val formats = mutableMapOf<String, SimpleDateFormat>()

    fun read(value: String, url: String): Long {
        // A relative label such as "7mos ago" loses precision with age.
        // Retain a known upload time for the same release rather than moving
        // every date forward, which makes the host rewrite unchanged rows.
        val existing = previous[url]?.date_upload ?: 0L
        if (existing in 1..now && ago.matches(value)) return existing
        return cache.getOrPut(value) { parse(value) }
    }

    private fun exact(value: String, pattern: String): java.util.Date? {
        val format = formats.getOrPut(pattern) { SimpleDateFormat(pattern, Locale.ENGLISH).apply { isLenient = false } }
        val pos = ParsePosition(0)
        return format.parse(value, pos)?.takeIf { pos.index == value.length }
    }

    private fun parse(value: String): Long {
        if (value.isBlank()) return 0L
        val day = value.substringBefore('T').substringBefore(' ')
        if (isoDay.matches(day)) return exact(day, "yyyy-MM-dd")?.time ?: 0L
        val calendar = Calendar.getInstance(Locale.ENGLISH).apply { timeInMillis = now }
        when (value.lowercase(Locale.ENGLISH)) {
            "now", "today", "just now" -> return now
            "yesterday" -> { calendar.add(Calendar.DAY_OF_MONTH, -1); return calendar.timeInMillis }
        }
        ago.matchEntire(value)?.let {
            val count = it.groupValues[1].toIntOrNull() ?: return 0L
            val unit = when (it.groupValues[2].lowercase(Locale.ENGLISH).take(2)) {
                "s", "se" -> Calendar.SECOND
                "m", "mi" -> Calendar.MINUTE
                "h", "hr", "ho" -> Calendar.HOUR_OF_DAY
                "d", "da" -> Calendar.DAY_OF_MONTH
                "w", "wk", "we" -> Calendar.WEEK_OF_YEAR
                "mo" -> Calendar.MONTH
                else -> Calendar.YEAR
            }
            calendar.add(unit, -count)
            return calendar.timeInMillis
        }
        for (pattern in dateFormats) {
            val date = exact(value, pattern) ?: continue
            if (pattern != "MMM d") return date.time
            val year = calendar.get(Calendar.YEAR)
            calendar.time = date
            calendar.set(Calendar.YEAR, year)
            if (calendar.timeInMillis > now) calendar.add(Calendar.YEAR, -1)
            return calendar.timeInMillis
        }
        return 0L
    }
}
