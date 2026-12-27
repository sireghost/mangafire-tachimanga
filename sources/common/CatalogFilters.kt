package eu.kanade.tachiyomi.extension.en.websource

import eu.kanade.tachiyomi.source.model.Filter
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

internal class Choice(label: String, private val options: Map<String, String>, initial: String = "") :
    Filter.Select<String>(label, options.keys.toTypedArray()) {
    init { state = options.values.indexOf(initial).coerceAtLeast(0) }
    fun value(): String? = options.values.elementAtOrNull(state)
    fun selectValue(value: String): Boolean {
        val index = options.values.indexOf(value)
        if (index < 0) return false
        state = index
        return true
    }
}
internal class Field(label: String) : Filter.Text(label)
internal class Option(label: String, val value: String) : Filter.CheckBox(label)
internal class Multiple(label: String, choices: Map<String, String>) :
    Filter.Group<Option>(label, choices.map { Option(it.key, it.value) }) {
    fun selected(): List<String> = state.filter { it.state }.map { it.value }
}
internal class Tag(label: String, val value: String) : Filter.TriState(label)
internal class Tags(label: String, choices: Map<String, String>) :
    Filter.Group<Tag>(label, choices.map { Tag(it.key, it.value) })

private val linkPrefix = Regex("""^(?:[a-zA-Z][a-zA-Z0-9+.-]*:)?//""")
internal fun looksLikeLink(value: String) = linkPrefix.containsMatchIn(value)

private val numericId = Regex("""[0-9]{1,12}""")
private val token = Regex("""[a-z_]+""")
private val sortKey = Regex("""[a-z0-9_]+:(?:asc|desc)""")
private val knownRatings = setOf("safe", "suggestive", "erotica", "pornographic")

// Both sites expose /browse links on credits and tags. Rebuild the link from
// public filter fields only. The app owns the active mirror, language and page.
internal fun browseLink(
    input: String, origin: String, page: Int, rating: String, origins: List<String>, language: String? = null,
): String? {
    if (!input.startsWith("https://", true) || input.length > 8192 ||
        unsafePath(input.substringBefore('?').substringBefore('#'))) return null
    val link = input.toHttpUrlOrNull() ?: return null
    if (link.port != 443 || link.username.isNotEmpty() || link.password.isNotEmpty() ||
        "https://${link.host}" !in origins || link.encodedPath !in setOf("/browse", "/browse/")) return null
    val fire = language != null
    val query = if (fire) "keyword" else "q"
    val values = linkedMapOf<String, String>()
    fun invalid(): Nothing = throw IOException("Unrecognized filter in this Browse link.")
    for (name in link.queryParameterNames) {
        val parts = link.queryParameterValues(name).filterNotNull().map(String::trim).filter(String::isNotEmpty).distinct()
        if (parts.isEmpty()) continue
        fun single() = parts.singleOrNull() ?: invalid()
        fun list(allowed: (String) -> Boolean): String {
            val entries = parts.flatMap { it.split(',') }.map(String::trim).distinct()
            if (!entries.all(allowed)) invalid()
            return entries.joinToString(",")
        }
        val value = when (name) {
            query -> single().takeIf { it.length <= 512 && it.none(Char::isISOControl) } ?: invalid()
            "authors", "artists", "genres_in", "genres_ex" -> list(numericId::matches)
            "demographics", "theme_ids" -> if (fire) list(numericId::matches) else continue
            "demos" -> if (!fire) list(numericId::matches) else continue
            "types", "statuses" -> list(token::matches)
            "content_rating" -> list(knownRatings::contains)
            "genres_mode", "theme_mode" -> {
                if (!fire && name == "theme_mode") continue
                single().takeIf { it == "or" || it == "and" } ?: invalid()
            }
            "min_chap", "max_chap", "year_from", "year_to" -> {
                val number = single().toIntOrNull() ?: invalid()
                if (number < 0 || name.startsWith("year_") && number !in 1..9999) invalid()
                number.toString()
            }
            "sort" -> single().takeIf(sortKey::matches) ?: invalid()
            else -> continue
        }
        values[name] = value
    }
    if (values.isEmpty()) return null
    fun reversed(low: String, high: String) = (values[low]?.toInt() ?: 0) > (values[high]?.toInt() ?: Int.MAX_VALUE)
    if (reversed("min_chap", "max_chap") || reversed("year_from", "year_to"))
        throw IOException("Check the year and chapter ranges in the Browse link.")
    val destination = "$origin/browse".toHttpUrl().newBuilder()
    if (language != null) destination.addQueryParameter("languages", language)
    for ((name, value) in values) destination.addQueryParameter(name, value)
    if ("content_rating" !in values) destination.addQueryParameter("content_rating", rating)
    if (page > 1) destination.addQueryParameter("page", page.toString())
    return destination.build().toString()
}
