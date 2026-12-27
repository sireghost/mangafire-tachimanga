package eu.kanade.tachiyomi.extension.en.websource

import eu.kanade.tachiyomi.source.model.SChapter
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

private val ago = Regex("""(?i)^(\d+)\s*(s|sec(?:ond)?|m|min(?:ute)?|h|hr|hour|d|day|w|wk|week|mo|month|y|yr|year)s?\s+ago$""")
private val isoDay = Regex("""\d{4}-\d\d-\d\d""")
private val shortDay = Regex("""[a-zA-Z]{3,9}\s+\d{1,2}""")
private val dateFormats = listOf("MMM d, yyyy", "d MMM yyyy")

// Keep mutable formatters local to a single chapter update. All relative dates
// in that update use the same reference time, even across a month boundary.
internal class ChapterDates(private val now: Long, history: List<SChapter> = emptyList()) {
    // Absolute dates are authoritative. Build an index only on sites that
    // actually returned relative times for this refresh.
    private val previous by lazy(LazyThreadSafetyMode.NONE) { history.associateBy { it.url } }
    private val cache = mutableMapOf<String, Long>()
    private val formats = mutableMapOf<String, SimpleDateFormat>()

    fun read(value: String, url: String): Long {
        // A relative label such as "7mos ago" loses precision with age.
        // Retain a known upload time for the same release rather than moving
        // every date forward, which makes the host rewrite unchanged rows.
        if ((value.endsWith("ago", true) && ago.matches(value)) || value.equals("today", true) ||
            value.equals("yesterday", true) || value.equals("just now", true) || value.equals("now", true)) {
            val existing = previous[url]?.date_upload ?: 0L
            if (existing in 1..now) return existing
        }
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
        if (shortDay.matches(value)) {
            // Parsing "Feb 29" without a year defaults to 1970, which
            // rejects a valid upload even in a leap year.
            val year = calendar.get(Calendar.YEAR)
            val current = exact("$value, $year", "MMM d, yyyy")
            if (current != null && current.time <= now) return current.time
            val previousYear = year - 1
            return exact("$value, $previousYear", "MMM d, yyyy")?.time ?: 0L
        }
        for (pattern in dateFormats) exact(value, pattern)?.let { return it.time }
        return 0L
    }
}
