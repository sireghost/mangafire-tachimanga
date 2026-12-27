package eu.kanade.tachiyomi.extension.en.websource

import android.app.Application
import android.content.SharedPreferences
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import okhttp3.HttpUrl.Companion.toHttpUrl
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.util.Locale

internal val ratings = if (IS_COMIX) linkedMapOf(
    "All ratings" to "safe,suggestive,erotica,pornographic",
    "Safe + Suggestive" to "safe,suggestive",
    "Safe only" to "safe", "Suggestive only" to "suggestive",
    "Erotica (18+)" to "erotica", "Pornographic (18+)" to "pornographic",
    "All 18+" to "erotica,pornographic",
) else linkedMapOf("All ratings" to "all", "Exclude 18+" to "0", "Only 18+" to "1")

private val editions = linkedMapOf(
    "Website order" to "", "Official" to "official", "Uncensored" to "uncensored", "Fan edition" to "fan",
    "Official uncensored" to "official+uncensored", "Fan uncensored" to "fan+uncensored",
    "Unofficial" to "unofficial",
)

internal class Options(id: Long) {
    private val saved: SharedPreferences = Injekt.get<Application>().getSharedPreferences("source_$id", 0)
    val rating: String get() = saved.getString("rating", null)?.takeIf { it in ratings.values } ?: ratings.values.first()
    val home: String get() = saved.getString("domain", null)?.takeIf { it in ORIGINS } ?: ORIGINS.first()
    val rank: Boolean get() = saved.getBoolean("rank", true)
    val merge: Boolean get() = IS_COMIX && saved.getBoolean("merge", false)
    val preferOfficial: Boolean get() = saved.getBoolean("prefer_official", false)
    val fast: Boolean get() = IS_COMIX && saved.getBoolean("fast", true)
    val labelUnknown: Boolean get() = IS_COMIX && saved.getBoolean("label_unknown", false)
    val fullCovers: Boolean get() = saved.getBoolean("full_covers", true)
    val showAliases: Boolean get() = saved.getBoolean("show_aliases", false)
    val mergeTitles: Boolean get() = MERGE_TITLES && saved.getBoolean("merge_titles", true)
    val webView: Boolean get() = saved.getBoolean("web_view", false)
    val edition: String get() = if (SERIES == "series") saved.getString("edition", null)
        ?.takeIf { it in editions.values }.orEmpty() else ""
    val showEdition: Boolean get() = SERIES == "series" && saved.getBoolean("show_edition", true)

    fun populate(screen: PreferenceScreen) {
        fun choice(id: String, label: String, help: String, choices: Map<String, String>) {
            screen.addPreference(ListPreference(screen.context).apply {
                key = id
                title = label
                summary = help
                entries = choices.keys.toTypedArray()
                entryValues = choices.values.toTypedArray()
                setDefaultValue(choices.values.first())
            })
        }
        fun toggle(id: String, label: String, help: String, default: Boolean) {
            screen.addPreference(SwitchPreferenceCompat(screen.context).apply {
                key = id
                title = label
                summary = help
                setDefaultValue(default)
            })
        }
        choice("rating", "Content rating", "Default for Popular, Latest, search and migration.", ratings)
        if (IS_COMIX) {
            choice("domain", "Comix domain", "Reader domains listed on comix.name share a catalog. Switch if a domain is unavailable.",
                ORIGINS.associateBy { it.substringAfter("https://") })
            toggle("merge", "Merge duplicate chapters", "Keep one release per numbered chapter. Refresh the list after changing this.", false)
            toggle("prefer_official", "Prefer official releases", "When merging, prioritize releases marked official by the site.", false)
            toggle("fast", "Fast chapter refresh", "Reuse matching releases for up to 24 hours. Merging always checks every page.", true)
            toggle("label_unknown", "Label uncredited releases", "Show Unknown Group in Scanlators for releases with no group credit. Refresh the list after changing this.", false)
        }
        toggle("rank", "Exact matches first", "Prioritize matching titles and ignore common edition tags during migration.", true)
        if (SERIES == "series") {
            choice("edition", "Preferred edition", "Break ties between exact matches. Searching for an edition takes priority.", editions)
            toggle("show_edition", "Show edition labels", "Use the title’s official or fan edition label when a chapter has no group.", true)
            if (MERGE_TITLES) toggle("merge_titles", "Merge exact title editions", "Combine only titles with the same normalized title, author and compatible artist. Refresh after changing this.", true)
            toggle("full_covers", "Full-size covers", "Prefer MangaDistrict’s complete cover image. Turn off to reduce image traffic.", true)
            toggle("web_view", "Use WebView", "Use the site's rendered pages if direct HTML loading fails. This may be slower.", false)
        } else {
            toggle("full_covers", "Full-size covers", "Prefer the original cover where available. Turn off to reduce image traffic.", true)
        }
        toggle("show_aliases", "Include alternative titles", "Show alternative names below the synopsis after refreshing a title.", false)
    }
}

private val missingCredits = setOf("n/a", "n.a.", "unknown", "none", "tba", "anonymous", "not available")
internal fun creditKey(value: String?): String {
    val key = canonical(value.orEmpty())
    return if (key in missingCredits || key.none { it.isLetterOrDigit() }) "" else key
}

// ToonGod indexes typographic and straight apostrophes separately. Don't
// rewrite quotation marks that are not part of a word.
private val apostrophe = Regex("""(?<=[\p{L}\p{N}])['’](?=[\p{L}\p{N}])""")
internal fun alternateApostrophes(term: String): String? {
    val replacement = if ('\'' in term) "’" else "'"
    return term.replace(apostrophe, replacement).takeIf { it != term }
}

// Only retain active, multi-page retries. Scope them to this source instance
// and the complete first-page URL, so other filters and searches stay separate.
internal class SearchContinuations(private val clock: () -> Long = System::nanoTime) {
    private val active = linkedMapOf<String, Long>()

    @Synchronized
    fun useRetry(first: String, page: Int): Boolean {
        if (active.isEmpty()) return false
        val now = clock()
        val iterator = active.values.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next() !in 0L until 300_000_000_000L) iterator.remove()
        }
        if (page == 1) active.remove(first)
        if (first !in active) return false
        remember(first)
        return true
    }

    @Synchronized
    fun remember(first: String) {
        active.remove(first)
        active[first] = clock()
        if (active.size > 8) active.remove(active.keys.first())
    }
}

// Only an explicit edition label inside brackets is authoritative. Words in
// the actual title and the absence of a group say nothing about translation.
internal fun editionLabel(title: String): String? {
    return when ((editionLabels(title) - "uncensored").singleOrNull()) {
        "official" -> "Official edition"
        "fan" -> "Fan edition"
        "unofficial" -> "Unofficial edition"
        else -> null
    }
}

/** A stable label for a source series when several edition pages are merged. */
internal fun mergedEditionLabel(title: String, path: String): String {
    var labels = editionLabels(title, strict = true)
    if (labels.isEmpty()) {
        // A missing label may still be explicit in the URL. Only accept an
        // additional suffix, never part of a word or the work's own name.
        val slug = canonical(path.substringAfter("/$SERIES/").substringBefore('/')).replace(tagSeparators, " ")
        val name = canonical(title).replace(punctuation, " ").trim()
        val suffix = slug.removePrefix("$name ")
        if (suffix != slug && suffix in mergeEditionTag) labels = editionLabels("($suffix)")
    }
    return when {
        "official" in labels && "uncensored" in labels -> "Official · Uncensored"
        "unofficial" in labels && "uncensored" in labels -> "Unofficial · Uncensored"
        "fan" in labels && "uncensored" in labels -> "Fan · Uncensored"
        "official" in labels -> "Official"
        "unofficial" in labels -> "Unofficial"
        "fan" in labels -> "Fan"
        "uncensored" in labels -> "Uncensored"
        else -> "Unlabeled"
    }
}

/** Preserve both the edition and the site's scanlator when a chapter has both. */
internal fun editionScanlator(group: String?, edition: String): String? {
    val scanlator = group?.trim().orEmpty()
    if (scanlator.isBlank()) return edition
    if (edition.split(" · ").any { scanlator.equals(it, true) } || scanlator.equals(edition, true)) return edition
    if (scanlator.startsWith("$edition · ", true)) return scanlator
    return "$edition · $scanlator"
}

private val genres: Map<String, String> = if (IS_COMIX) linkedMapOf(
    "Action" to "6", "Adult" to "87264", "Adventure" to "7", "Boys Love" to "8", "Comedy" to "9",
    "Crime" to "10", "Drama" to "11", "Ecchi" to "87265", "Fantasy" to "12", "Girls Love" to "13",
    "Harem" to "40", "Hentai" to "87266", "Historical" to "14", "Horror" to "15", "Isekai" to "16",
    "Magical Girls" to "17", "Mature" to "87267", "Mecha" to "18", "Medical" to "19", "Mystery" to "20",
    "Philosophical" to "21", "Psychological" to "22", "Romance" to "23", "Sci-Fi" to "24",
    "Slice of Life" to "25", "Smut" to "87268", "Sports" to "26", "Superhero" to "27", "Thriller" to "28",
    "Tragedy" to "29", "Wuxia" to "30",
) else {
    val names = if (SERIES == "webtoon") {
        "Action|Adventure|AI Art|BL|Borderline H|Comedy|Crime|Drama|Ecchi|Explicit Sex|Fantasy|Full Color|Ghosts|GL|" +
            "Harem|Historical|Horror|Incest|Isekai|Josei|Magical|Martial Arts|Mature|Mystery|Psychological|Romance|" +
            "School Life|Sci-Fi|Shoujo|Shounen|Slice of Life|Smut|Sport|Supernatural|Thriller|Uncensored|Vampire|Yuri"
    } else {
        "3D|3D Anime|Action|Adapted to Anime|Adventure|AI Art|Aliens|Animal Characteristics|Animation|" +
            "Based on Another Work|BL|BL Uncensored|Borderline H|Cohabitation|Collection of Stories|Comedy|" +
            "Comics|Cooking|Coworkers|Crime|Crossdressing|Delinquents|Demons|Detectives|Doujinshi|Drama|" +
            "Ecchi|Explicit Sex|Fantasy|Fetish|Full Color|Gender Bender|Ghosts|GL|Gyaru|Harem|Hentai Anime|" +
            "Historical|Horror|Incest|Isekai|Japanese Webtoons|Josei|Light Novels|Mafia|Magic|Magical Girl|" +
            "Manhua|Manhwa|Martial Arts|Mature Romance|Mecha|Medical|Military|Monster Girls|Monsters|Motion|" +
            "Music|Mystery|Ninja|Nudity|OEL|One Shot|Parody Anime|Person in a Strange World|Police|Psychological|" +
            "Reincarnation|Reverse Harem|Romance|Salaryman|Samurai|School Life|Sci-Fi|Seinen|Sexual Abuse|" +
            "Sexual Content|Shoujo|Shoujo-ai|Shounen|Shounen-ai|Siblings|Slice of Life|Smut|Sports|" +
            "Summoned Into Another World|Superheroes|Supernatural|Survival|Thriller|Time Travel|Transfer Students|" +
            "Uncensored|Uncensored Anime|Vampires|Violence|Virtual Reality|Web Novels|Webtoons|Western|Work Life|" +
            "Yaoi|Yuri|Zombies"
    }
    names.split('|').associateWith {
        it.lowercase(Locale.ROOT).replace(' ', '-')
    }
}
private val statuses = if (IS_COMIX) linkedMapOf("Releasing" to "releasing",
    "Finished" to "finished", "On hiatus" to "on_hiatus", "Discontinued" to "discontinued",
    "Not yet released" to "not_yet_released")
    else linkedMapOf("Ongoing" to "on-going", "Completed" to "end",
        "Cancelled" to "canceled", "On hold" to "on-hold", "Upcoming" to "upcoming")
private val orders = if (IS_COMIX) linkedMapOf(
    "Default" to "", "Best match" to "relevance:desc", "Latest update" to "latest",
    "Recently added" to "created_at:desc", "Title (A–Z)" to "title:asc", "Title (Z–A)" to "title:desc",
    "Year (newest)" to "year:desc", "Year (oldest)" to "year:asc", "Highest rated" to "score:desc",
    "Most viewed this week" to "views_7d:desc", "Most viewed this month" to "views_30d:desc",
    "Most viewed in 90 days" to "views_90d:desc", "Most viewed all time" to "views_total:desc",
    "Most followed" to "follows_total:desc")
    else linkedMapOf("Default" to "", "Latest" to "latest", "A–Z" to "alphabet", "Highest rated" to "rating",
        "Trending" to "trending", "Most views" to "views", "Recently added" to "new-manga")

internal fun filters(rating: String): FilterList {
    val list = mutableListOf<Filter<*>>(Choice("Content rating", ratings, rating), Choice("Sort by", orders))
    if (IS_COMIX) list.addAll(listOf(
        Multiple("Types", linkedMapOf("Manga" to "manga", "Manhwa" to "manhwa", "Manhua" to "manhua", "Other" to "other")),
        Tags("Genres", genres),
        Tags("Formats", linkedMapOf("4-Koma" to "93164", "Adaptation" to "93167", "Anthology" to "93165",
            "Award Winning" to "93166", "Doujinshi" to "93168", "Full Color" to "93172", "Long Strip" to "93170",
            "Oneshot" to "93169", "Web Comic" to "93171")),
        Tags("Tags", linkedMapOf(
            "Adapted to Anime" to "98886", "Animal Sidekick" to "98913", "Award-Winning Work" to "98889",
            "Based on a Korean Novel" to "98957", "Based on a Novel" to "98891", "Beautiful Female Lead" to "98919",
            "Business" to "98892", "Cat/s" to "98915", "Comedic Undertone" to "98920", "Economics" to "98893",
            "European Ambience" to "98871", "Full Color (tag)" to "98872", "Game Show" to "99014",
            "Handsome Male Lead" to "98926", "Kind Male Lead" to "98930", "Knight/s" to "98873", "Magic" to "99043",
            "Modern Era" to "98965", "Nobility/Aristocracy" to "98876", "Politics" to "98903",
            "Quirky Character/s" to "98904", "Regression" to "98878", "Strong Female Lead" to "98881",
            "Time Rewind" to "98882", "Tragic Past" to "98883", "Webtoon/Webcomic" to "98884",
            "High School Student/s" to "98961", "Love Triangle/s" to "98981", "Young Male Lead" to "99099",
            "Rivalry" to "99185", "Abusive Mother" to "99232",
        )),
        Choice("Match genres, formats and tags", linkedMapOf("All selected" to "", "Any selected" to "or")),
        Multiple("Demographic", linkedMapOf("Josei" to "3", "Seinen" to "4", "Shoujo" to "1", "Shounen" to "2")),
        Multiple("Status", statuses), Field("Min chapters"), Field("Max chapters"), Field("Year from"), Field("Year to"),
    ))
    else list.addAll(listOf(Multiple("Genres", genres),
        Choice("Match genres", linkedMapOf("Any selected" to "", "All selected" to "1")), Multiple("Status", statuses),
        Field("Author"), Field("Artist"), Field("Release year")))
    list.add(Filter.Header("$DISPLAY $BUILD_VERSION"))
    return FilterList(*list.toTypedArray())
}

internal fun catalogUrl(origin: String, page: Int, query: String, filters: FilterList, rating: String,
                        order: String = ""): String {
    require(page > 0 && origin in ORIGINS)
    fun choice(name: String) = filters.filterIsInstance<Choice>().firstOrNull { it.name == name }?.value()
    fun selected(name: String) = filters.filterIsInstance<Multiple>().firstOrNull { it.name == name }?.selected().orEmpty()
    fun field(name: String) = filters.filterIsInstance<Field>().firstOrNull { it.name == name }?.state?.trim().orEmpty()
    fun number(name: String): Int? {
        val raw = field(name)
        if (raw.isBlank()) return null
        return raw.toIntOrNull()?.takeIf { it >= 0 && (!name.contains("year", true) || it in 1..9999) }
            ?: throw IOException("Enter a valid number for $name.")
    }
    val sort = order.ifEmpty { choice("Sort by").orEmpty() }
    val genre = selected("Genres")
    val status = selected("Status")
    val term = query.trim()
    val search = term.isNotBlank() || rating != "all" || genre.isNotEmpty() || status.isNotEmpty() ||
        filters.filterIsInstance<Field>().any { it.state.isNotBlank() }
    val path = if (IS_COMIX) "/browse" else (if (search) "/" else "/$ARCHIVE/") +
        (if (page > 1) "page/$page/" else "")
    val url = "$origin$path".toHttpUrl().newBuilder()
    fun put(key: String, value: String?) {
        if (!value.isNullOrBlank()) url.addQueryParameter(key, value)
    }
    if (IS_COMIX) {
        val tags = filters.filterIsInstance<Tags>().flatMap { it.state }
        val include = tags.filter { it.isIncluded() }.map { it.value }
        val exclude = tags.filter { it.isExcluded() }.map { it.value }
        put("q", term)
        if (sort != "latest") put("sort", sort.ifEmpty { if (term.isNotBlank()) "relevance:desc" else "" })
        put("types", selected("Types").joinToString(","))
        put("content_rating", rating)
        put("genres_in", include.joinToString(","))
        put("genres_ex", exclude.joinToString(","))
        if (include.size > 1) put("genres_mode", choice("Match genres, formats and tags"))
        put("demos", selected("Demographic").joinToString(","))
        put("statuses", status.joinToString(","))
        val min = number("Min chapters")
        val max = number("Max chapters")
        val from = number("Year from")
        val until = number("Year to")
        if (min != null && max != null && min > max || from != null && until != null && from > until)
            throw IOException("Check the range in Filters.")
        put("min_chap", min?.toString())
        put("max_chap", max?.toString())
        put("year_from", from?.toString())
        put("year_to", until?.toString())
        if (page > 1) put("page", page.toString())
    } else {
        if (search) {
            url.addQueryParameter("s", term).addQueryParameter("post_type", "wp-manga")
            if (rating != "all") put("adult", rating)
            for (entry in genre) put("genre[]", entry)
            if (genre.size > 1) put("op", choice("Match genres"))
            for (entry in status) put("status[]", entry)
            put("author", field("Author"))
            put("artist", field("Artist"))
            put("release", number("Release year")?.toString())
        }
        put("m_orderby", if (!search && sort == "latest") "modified" else sort)
    }
    return url.build().toString()
}
