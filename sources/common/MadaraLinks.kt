package eu.kanade.tachiyomi.extension.en.websource

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

private val pagedArchive by lazy { Regex("""/(?:$ARCHIVE/)?page/[1-9]\d*/?""") }
private val repeatedFilter = Regex("""(genre|status)\[\d*]""")

// Recreate a pasted catalog search using the same options as the filter UI.
// Never replay a different host, arbitrary URL path, page, or tracking data.
internal fun madaraLink(input: String, origin: String, page: Int, defaultRating: String): String? {
    if (!input.startsWith("https://", true) || input.length > 8192 ||
        unsafePath(input.substringBefore('?').substringBefore('#'))) return null
    val url = input.toHttpUrlOrNull() ?: return null
    if (!sourceHost(url.host) || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    val path = url.encodedPath
    val archive = path == "/$ARCHIVE" || path == "/$ARCHIVE/" || path.startsWith("/$ARCHIVE/page/")
    if (path != "/" && path != "/$ARCHIVE" && path != "/$ARCHIVE/" && !pagedArchive.matches(path)) return null
    fun invalid(): Nothing = throw IOException("Unrecognized filter in this catalog link.")
    fun field(key: String): String {
        val values = url.queryParameterValues(key).filterNotNull().map(String::trim).filter(String::isNotEmpty).distinct()
        if (values.isEmpty()) return ""
        return values.singleOrNull()?.takeIf { it.length <= 512 && it.none(Char::isISOControl) } ?: invalid()
    }
    val parameters = url.queryParameterNames
    val type = field("post_type")
    if (type.isNotEmpty() && type != "wp-manga") return null
    if (!archive && type.isEmpty() && "s" !in parameters) return null
    val rating = field("adult").ifEmpty { defaultRating }
    if (rating !in ratings.values) invalid()
    val choices = filters(rating)
    fun choose(label: String, value: String) {
        if (value.isEmpty()) return
        val field = choices.filterIsInstance<Choice>().single { it.name == label }
        if (!field.selectValue(value)) invalid()
    }
    val sort = field("m_orderby")
    choose("Sort by", if (sort == "modified") "latest" else sort)
    choose("Match genres", field("op").takeUnless { it == "0" }.orEmpty())
    for (option in choices.filterIsInstance<Field>()) {
        option.state = when (option.name) {
            "Author" -> field("author")
            "Artist" -> field("artist")
            "Release year" -> field("release")
            else -> continue
        }
    }
    for (key in parameters) {
        val name = repeatedFilter.matchEntire(key)?.groupValues?.get(1) ?: continue
        val label = if (name == "genre") "Genres" else "Status"
        val options = choices.filterIsInstance<Multiple>().single { it.name == label }.state
        for (value in url.queryParameterValues(key).filterNotNull().filter(String::isNotBlank)) {
            val option = options.firstOrNull { it.value == value } ?: invalid()
            option.state = true
        }
    }
    return catalogUrl(origin, page, field("s"), choices, rating)
}
