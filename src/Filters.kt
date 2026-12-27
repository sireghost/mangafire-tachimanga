package eu.kanade.tachiyomi.extension.all.mangafireweb

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException

private val genres = linkedMapOf(
    "Action" to "1", "Adult" to "268929", "Adventure" to "78",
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
    "Manga" to "manga", "Manhwa" to "manhwa", "Manhua" to "manhua",
    "Other" to "other",
)

private val themes = linkedMapOf(
    "Aliens" to "268933", "Animals" to "268934", "Cooking" to "268935",
    "Crossdressing" to "268936", "Delinquents" to "268937", "Demons" to "268938",
    "Genderswap" to "268939", "Ghosts" to "268940", "Gyaru" to "268941", "Harem" to "268942",
    "Mafia" to "268945", "Magic" to "268946", "Martial Arts" to "268947", "Military" to "268948",
    "Monster Girls" to "268949", "Monsters" to "268950", "Music" to "268951", "Ninja" to "268952",
    "Office Workers" to "268953", "Police" to "268954", "Post-Apocalyptic" to "268955",
    "Reincarnation" to "268956", "Reverse Harem" to "268957", "Samurai" to "268958",
    "School Life" to "268959", "Supernatural" to "268961", "Survival" to "268962",
    "Time Travel" to "268963", "Traditional Games" to "268964", "Vampires" to "268965",
    "Video Games" to "268966", "Villainess" to "268967", "Virtual Reality" to "268968", "Zombies" to "268969",
)

private val formats = linkedMapOf(
    "4-Koma" to "268970", "Adaptation" to "268973", "Anthology" to "268971",
    "Award Winning" to "268972", "Doujinshi" to "268974", "Full Color" to "268978",
    "Long Strip" to "268976", "Oneshot" to "268975", "Web Comic" to "268977",
)

private val demographics = linkedMapOf(
    "Josei" to "268919", "Kodomo" to "340652", "Seinen" to "268920",
    "Shoujo" to "268917", "Shounen" to "268918",
)

private val statuses = linkedMapOf(
    "Releasing" to "releasing", "Finished" to "finished",
    "On hiatus" to "on_hiatus", "Discontinued" to "discontinued",
    "Not yet released" to "not_yet_released",
)

private val sorts = linkedMapOf(
    "Default" to "", "Best match" to "relevance:desc", "Recently updated" to "latest",
    "Recently added" to "created_at:desc", "Title (A–Z)" to "title:asc",
    "Year (newest)" to "year:desc", "Highest rated" to "score:desc",
    "Rank" to "rank:asc", "Trending" to "trending:desc",
    "Most viewed this week" to "views_7d:desc", "Most viewed this month" to "views_30d:desc",
    "Most viewed all time" to "views_total:desc", "Most followed" to "follows_total:desc",
)

internal class ContentRating : Filter.Select<String>("Content rating", contentRatings.keys.toTypedArray())
internal class Order : Filter.Select<String>("Sort by", sorts.keys.toTypedArray())
internal class YearFrom : Filter.Text("Release year from")
internal class YearTo : Filter.Text("Release year to")
internal class MinChapters : Filter.Text("Minimum chapters")
internal class MaxChapters : Filter.Text("Maximum chapters")

internal fun mangaFireFilters(rating: String, name: String) = FilterList(
    ContentRating().apply { state = contentRatings.values.indexOf(rating).coerceAtLeast(0) },
    Tags("Genres", genres), Multiple("Types", types), Multiple("Status", statuses),
    YearFrom(), YearTo(), MinChapters(), MaxChapters(), Order(),
    Tags("Themes", themes), Tags("Formats", formats), Tags("Demographic", demographics),
    Choice("Match selected tags", linkedMapOf("All selected" to "", "Any selected" to "or")),
    Filter.Header("$name $BUILD_VERSION"),
)

/** Snapshot all choices before the first request. A migration retry must never
 * expand a deliberately filtered search or change the source's default rating. */
internal class SearchFilters(filters: FilterList) {
    val rating = filters.filterIsInstance<ContentRating>().firstOrNull()?.state?.let {
        contentRatings.values.elementAtOrNull(it)
    }
    private val order = filters.filterIsInstance<Order>().firstOrNull()?.state ?: 0
    private val yearFrom = filters.filterIsInstance<YearFrom>().firstOrNull()?.state.orEmpty()
    private val yearTo = filters.filterIsInstance<YearTo>().firstOrNull()?.state.orEmpty()
    private val min = filters.filterIsInstance<MinChapters>().firstOrNull()?.state.orEmpty()
    private val max = filters.filterIsInstance<MaxChapters>().firstOrNull()?.state.orEmpty()
    private val multiple = filters.filterIsInstance<Multiple>()
    private val types = multiple.firstOrNull { it.name == "Types" }?.selected().orEmpty().joinToString(",")
    private val statuses = multiple.firstOrNull { it.name == "Status" }?.selected().orEmpty().joinToString(",")
    private val included = mutableListOf<String>()
    private val themes = mutableListOf<String>()
    private val demographics = mutableListOf<String>()
    private val excluded = mutableListOf<String>()

    init {
        // The website combines formats and genres. Exclusions from *all*
        // groups go in genres_ex, including theme and demographic IDs.
        for (group in filters.filterIsInstance<Tags>()) {
            val selected = when (group.name) {
                "Themes" -> themes
                "Demographic" -> demographics
                else -> included
            }
            for (tag in group.state) {
                if (tag.isIncluded()) selected.add(tag.value)
                if (tag.isExcluded()) excluded.add(tag.value)
            }
        }
    }

    private val anyTag = included.isNotEmpty() || themes.isNotEmpty() || demographics.isNotEmpty()
    private val matchAny = anyTag && filters.filterIsInstance<Choice>().any { it.value() == "or" }
    val custom = order != 0 || anyTag || excluded.isNotEmpty() || types.isNotEmpty() || statuses.isNotEmpty() ||
        yearFrom.isNotBlank() || yearTo.isNotBlank() || min.isNotBlank() || max.isNotBlank()

    fun url(edition: Edition, page: Int, term: String, ratings: String) = browseUrl(
        edition, page, term, order = sorts.values.elementAtOrNull(order).orEmpty(),
        genre = included.joinToString(","), contentRating = ratings, type = types, status = statuses,
        excludes = excluded.joinToString(","), themes = themes.joinToString(","),
        demographics = demographics.joinToString(","), matchAny = matchAny,
        yearFrom = yearFrom, yearTo = yearTo, minChapters = min, maxChapters = max,
    )
}

internal fun browseUrl(
    edition: Edition, page: Int, query: String = "", order: String = "", genre: String = "",
    contentRating: String = "", type: String = "", status: String = "",
    excludes: String = "", themes: String = "", demographics: String = "", matchAny: Boolean = false,
    yearFrom: String = "", yearTo: String = "", minChapters: String = "", maxChapters: String = "",
): String {
    require(page > 0) { "Invalid catalog page" }
    fun number(value: String, name: String, allowed: IntRange): Int? {
        if (value.isBlank()) return null
        return value.trim().toIntOrNull()?.takeIf { it in allowed }
            ?: throw IOException("Enter a valid number for $name.")
    }
    val from = number(yearFrom, "Release year from", 1..9999)
    val until = number(yearTo, "Release year to", 1..9999)
    val min = number(minChapters, "Minimum chapters", 0..Int.MAX_VALUE)
    val max = number(maxChapters, "Maximum chapters", 0..Int.MAX_VALUE)
    if (from != null && until != null && from > until || min != null && max != null && min > max)
        throw IOException("Check the year and chapter ranges in Filters.")
    val url = "$SITE/browse".toHttpUrl().newBuilder()
        .addQueryParameter("languages", edition.siteCode)
    if (query.isNotBlank()) url.addQueryParameter("keyword", query.trim())
    if (order != "latest") {
        if (order.isNotEmpty()) url.addQueryParameter("sort", order)
        else if (query.isNotBlank()) url.addQueryParameter("sort", "relevance:desc")
    }
    if (contentRating.isNotEmpty()) url.addQueryParameter("content_rating", contentRating)
    if (genre.isNotEmpty()) url.addQueryParameter("genres_in", genre)
    if (excludes.isNotEmpty()) url.addQueryParameter("genres_ex", excludes)
    if (themes.isNotEmpty()) url.addQueryParameter("theme_ids", themes)
    if (demographics.isNotEmpty()) url.addQueryParameter("demographics", demographics)
    if (matchAny) {
        url.addQueryParameter("genres_mode", "or")
        url.addQueryParameter("theme_mode", "or")
    }
    if (type.isNotEmpty()) url.addQueryParameter("types", type)
    if (status.isNotEmpty()) url.addQueryParameter("statuses", status)
    if (from != null) url.addQueryParameter("year_from", from.toString())
    if (until != null) url.addQueryParameter("year_to", until.toString())
    if (min != null) url.addQueryParameter("min_chap", min.toString())
    if (max != null) url.addQueryParameter("max_chap", max.toString())
    if (page > 1) url.addQueryParameter("page", page.toString())
    return url.build().toString()
}
