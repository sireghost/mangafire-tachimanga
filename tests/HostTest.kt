package test.mangafireweb

import android.app.Application
import android.webkit.WebView
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.extension.all.mangafireweb.*
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.getPreferenceKey
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import test.host.checkConcurrentSearch
import test.host.checkShortChapterList
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import java.io.File
import java.io.IOException
import java.util.TimeZone

private const val path = "/title/ab12-example"
private const val cover = "https://mfcdn.nl/images/poster/example.webp?mf_cover=1.6.13"
private const val pageBase = "https://k99.mfcdn1.xyz/mf/test-page-"

private class Playback : Browser {
    val requests = mutableListOf<Pair<String, JSONObject>>()
    var resume = 0
    var invalidImage = false
    var invalidChapter = false
    private val info = JSONObject().put("title", "Example").put("url", path).put("cover", cover)
        .put("author", "Someone").put("artist", "Artist").put("status", "Releasing")
        .put("description", "Example transcription").put("genres", "Drama, Adventure")

    override suspend fun read(url: String, options: JSONObject): JSONObject {
        requests.add(url to options)
        check(url.startsWith("$SITE/"))
        check(options.getString("flag") == "gb" && options.getString("language") == "English")
        return when (options.getString("action")) {
            "catalog" -> JSONObject().put("items", JSONArray().put(info)).put("next", true)
            "series" -> {
                val items = JSONArray()
                if (options.optBoolean("chapters")) {
                    for (n in 0 until (if (resume > 0) resume else 41)) {
                        val parent = if (invalidChapter) "/title/other" else path
                        items.put(
                            JSONObject().put("url", "$parent/chapter/abc$n")
                                .put("number", "Ch. " + if (n < 2) "39.5" else (41 - n).toString())
                                .put("name", "Opening").put("volume", "Vol 1").put("official", n == 0)
                                .put("date", "2 days ago")
                        )
                    }
                }
                JSONObject().put("info", info).put("chapters", items).put("resume", resume)
            }
            "reader" -> {
                val pages = JSONArray()
                for (n in 1..97) pages.put(if (invalidImage) "http://localhost/bad" else "$pageBase$n.webp")
                JSONObject().put("pages", pages)
            }
            else -> error("Unexpected action")
        }
    }
}

private suspend fun rejects(block: suspend () -> Any?) {
    try {
        block()
        error("Expected an unsafe or inconsistent response to be rejected")
    } catch (expected: IOException) {
        check(!expected.message.isNullOrEmpty())
    }
}

private fun FilterList.tag(group: String, name: String, exclude: Boolean = false) {
    val tag = filterIsInstance<Tags>().single { it.name == group }.state.single { it.name == name }
    tag.state = if (exclude) Filter.TriState.STATE_EXCLUDE else Filter.TriState.STATE_INCLUDE
}

private fun FilterList.choose(group: String, vararg names: String) {
    val options = filterIsInstance<Multiple>().single { it.name == group }.state
    for (name in names) options.single { it.name == name }.state = true
}

private suspend fun advancedSearch(source: HttpSource, playback: Playback) {
    val filters = source.getFilterList()
    val sizes = filters.filterIsInstance<Tags>().associate { it.name to it.state.size }
    check(sizes == mapOf("Genres" to 30, "Themes" to 34, "Formats" to 9, "Demographic" to 5))
    filters.tag("Genres", "Action")
    filters.tag("Genres", "Adventure")
    filters.tag("Genres", "Horror", true)
    filters.tag("Themes", "Reincarnation")
    filters.tag("Themes", "Magic", true)
    filters.tag("Formats", "Full Color")
    filters.tag("Formats", "Long Strip", true)
    filters.tag("Demographic", "Shounen", true)
    filters.tag("Demographic", "Josei")
    filters.choose("Types", "Manhwa", "Manhua")
    filters.choose("Status", "Releasing", "On hiatus")
    filters.filterIsInstance<Choice>().single().state = 1
    val sort = filters.filterIsInstance<Order>().single()
    sort.state = sort.displayValues.indexOf("Most followed")
    val before = playback.requests.size
    source.getSearchManga(1, "Book", filters)
    val url = playback.requests.last().first.toHttpUrl()
    check(url.queryParameter("genres_in") == "1,78,268978")
    check(url.queryParameter("genres_ex") == "530,268946,268976,268918")
    check(url.queryParameter("theme_ids") == "268956")
    check(url.queryParameter("demographics") == "268919")
    check(url.queryParameter("types") == "manhwa,manhua" && url.queryParameter("statuses") == "releasing,on_hiatus")
    check(url.queryParameter("sort") == "follows_total:desc")
    check(url.queryParameter("genres_mode") == "or" && url.queryParameter("theme_mode") == "or")
    val byTheme = source.getFilterList()
    byTheme.tag("Themes", "Magic", true)
    source.getSearchManga(1, "Different result", byTheme)
    check(playback.requests.size == before + 2)
    check(playback.requests.last().first.toHttpUrl().queryParameter("genres_ex") == "268946")
    val clean = source.getFilterList()
    check(clean.filterIsInstance<Tags>().all { tags -> tags.state.all { it.isIgnored() } })
    val shared = "$SITE/browse?languages=fr&authors=340648&authors=340653&theme_ids=268946&genres_ex=530" +
        "&demographics=268918&keyword=A+%26+B&content_rating=safe&sort=title%3Aasc&page=6&tracking=42#ignored"
    source.getSearchManga(2, shared, FilterList())
    val imported = playback.requests.last().first.toHttpUrl()
    check(imported.queryParameter("languages") == "en" && imported.queryParameter("authors") == "340648,340653")
    check(imported.queryParameter("keyword") == "A & B" && imported.queryParameter("page") == "2")
    check(imported.queryParameter("content_rating") == "safe" && imported.queryParameter("theme_ids") == "268946")
    check(imported.fragment == null && "tracking" !in imported.queryParameterNames)
    source.getSearchManga(1, "$SITE/browse?artists=306613", FilterList())
    check(playback.requests.last().first.toHttpUrl().queryParameter("content_rating") == ALL_RATINGS)
    val after = playback.requests.size
    for (bad in listOf("year_from=2025&year_to=2024", "year_to=10000", "min_chap=4&max_chap=2",
        "genres_in=abcd", "theme_ids=1,0x", "content_rating=unknown", "keyword=A&keyword=B")) {
        rejects { source.getSearchManga(1, "$SITE/browse?$bad", FilterList()) }
    }
    for (other in listOf("//other.invalid/book", "ftp://example.invalid/", "https://comix.li/browse?genres_in=1")) {
        check(source.getSearchManga(1, other, FilterList()).mangas.isEmpty())
    }
    check(playback.requests.size == after)
    println("Passed MangaFire grouped filters, exclusions, creator links and forced source language.")
}

private suspend fun checkQueues() = coroutineScope {
    val before = WebView.visited.size
    val opened = WebView.destroyed
    fun start(action: String, url: String, list: Boolean = false) = launch(start = CoroutineStart.UNDISPATCHED) {
        SiteBrowser.read(SITE + url, JSONObject().put("action", action).put("chapters", list))
    }
    val first = start("series", path, true)
    val second = start("series", "/title/xyz-second", true)
    val search = start("catalog", "/browse?keyword=example")
    val reader = start("reader", "$path/chapter/abc0")
    check(WebView.visited.drop(before) == listOf("$SITE$path", "$SITE/browse?keyword=example", "$SITE$path/chapter/abc0"))
    check(WebView.imageLoading.drop(before) == listOf(false, false, true))
    second.cancelAndJoin()
    listOf(first, search, reader).forEach { it.cancelAndJoin() }
    check(WebView.destroyed == opened + 3)
    val one = start("catalog", "/browse?keyword=first")
    val two = start("catalog", "/browse?keyword=second")
    val three = start("catalog", "/browse?keyword=third")
    check(WebView.visited.size == before + 5)
    three.cancelAndJoin()
    one.cancelAndJoin()
    two.cancelAndJoin()
    check(WebView.destroyed == opened + 5)
}

private suspend fun checkMigrationSearch() {
    val requests = mutableListOf<String>()
    val all = "safe,suggestive,erotica,pornographic"
    val adults = "erotica,pornographic"
    var general = listOf("Different title", "Autumn River Pact")
    var targeted = listOf("Another story", "Autumn River Pact")
    var fail = false
    val source = MangaFire(Edition.EN, Browser { url, options ->
        check(options.getString("action") == "catalog")
        requests.add(url)
        if (fail) throw IOException("Site is unavailable")
        val query = url.toHttpUrl()
        check(query.queryParameter("languages") == "en")
        val titles = if (query.queryParameter("content_rating") == adults) targeted else general
        val items = JSONArray()
        for (title in titles) items.put(JSONObject().put("title", title).put("url", "/title/" + title.replace(" ", "")))
        JSONObject().put("items", items).put("next", titles.isNotEmpty())
    })
    fun ratings() = requests.map { it.toHttpUrl().queryParameter("content_rating") }
    val plain = source.getSearchManga(1, "autumn river pact", source.getFilterList())
    check(plain.mangas.first().title == "Autumn River Pact" && plain.hasNextPage)
    check(ratings() == listOf(all))
    requests.clear()
    general = listOf("Only a partial match")
    val missing = source.getSearchManga(1, "[18+] Autumn  River Pact (Official)", FilterList())
    check(ratings() == listOf(all, adults))
    check(requests.all { it.toHttpUrl().queryParameter("keyword") == "Autumn River Pact" })
    check(missing.mangas.map { it.title } == listOf("Autumn River Pact", "Only a partial match"))
    requests.clear()
    general = emptyList()
    val empty = source.getSearchManga(1, "Autumn River Pact", FilterList())
    check(ratings() == listOf(all, adults) && empty.mangas.single().title == "Autumn River Pact" && !empty.hasNextPage)
    requests.clear()
    targeted = listOf("Different story")
    check(source.getSearchManga(1, "Missing title", FilterList()).mangas.isEmpty())
    check(ratings() == listOf(all, adults))
    requests.clear()
    val safe = source.getFilterList()
    safe.filterIsInstance<ContentRating>().single().state = 2
    check(source.getSearchManga(1, "Autumn River Pact", safe).mangas.isEmpty())
    source.getSearchManga(2, "Autumn River Pact", FilterList())
    source.getSearchManga(1, "", FilterList())
    check(ratings() == listOf("safe", all, all))
    requests.clear()
    fail = true
    rejects { source.getSearchManga(1, "Autumn River Pact", FilterList()) }
    check(requests.size == 1)
    check(searchTitle("A Story (Part Two)") == "A Story (Part Two)")
    check(searchTitle("A [Manhwa] Story") == "A [Manhwa] Story")
    check(searchTitle("A Story (Uncensored) [R-18]") == "A Story")
    check(searchTitle(" [18+] ") == "[18+]")
    for (title in listOf("A Story (The Official Guide)", "A Story [The Fan]", "A Story (Uncensored 이야기)",
        "(Adult Swim) A Story", "A (Official) Story", "A Story (Official 2022)", "A Story (10th Edition)")) {
        check(searchTitle(title) == title && mergeNormalizedTitle(title) == title && editionLabels(title).isEmpty())
    }
    for (title in listOf("[18+]A Story(R-19)", "A Story (Official, Uncensored)", "[R 18] A Story [Mature]",
        "A Story [18 +] (Uncensored Fan Edition)", "[Manhwa] A Story (Official Translation)")) {
        check(searchTitle(title) == "A Story") { "Unrecognized search label in $title" }
    }
    check(exactMergeKey("A Story (Official)") == exactMergeKey("A Story (Uncensored Fan Edition)"))
    check(exactMergeKey("A Story (Official Release)") != exactMergeKey("A Story"))
    check(exactMergeKey("A Story") != exactMergeKey("A Story!"))
    check(searchTitle("[18+] A Story (A Fan) (Official)") == "A Story (A Fan)")
    check(editionLabels("A Story (Official/Uncensored)") == setOf("official", "uncensored"))
}

private suspend fun checkRefreshGuards() {
    val hits = mutableListOf<Boolean>()
    var changed = false
    var changedSlug = false
    var returned = path
    var missing = false
    var date = "3 hours ago"
    val old = (0 until 105).toList()
    // A release beyond the 80 links known to the WebView moved to the
    // front. Another was removed, so a simple URL deduplication is unsafe.
    val new = listOf(95) + old.filterNot { it == 95 || it == 43 }
    val source = MangaFire(Edition.EN, Browser { _, options ->
        val fast = options.has("previous")
        hits += fast
        val info = JSONObject().put("url", returned).put("title", "Example")
        val response = JSONObject().put("info", info)
        if (options.optBoolean("chapters")) {
            val selected = when {
                missing -> emptyList()
                fast && changed -> new.take(21)
                changed -> new
                else -> old
            }
            val rows = JSONArray()
            for (id in selected) {
                val base = if (changedSlug && id == 95) "/title/ab12-renamed" else path
                rows.put(JSONObject().put("url", "$base/chapter/x$id")
                    .put("number", "Ch. " + (110 - id)).put("date", date))
            }
            response.put("chapters", rows).put("resume", if (fast && changed && !missing) 20 else 0)
        }
        response
    })
    val manga = SManga.create().apply { url = path; title = "Example" }
    val history = source.getMangaUpdate(manga, emptyList(), true, true).chapters
    check(history.size == 105 && hits == listOf(false))
    changed = true
    date = "4 hours ago"
    val reordered = source.getMangaUpdate(manga, history, true, true)
    check(hits == listOf(false, true, false))
    check(reordered.chapters.map { it.url } == new.map { "$path/chapter/x$it" })
    check(reordered.chapters.first().date_upload == history[95].date_upload)
    check(history.map { it.url } == old.map { "$path/chapter/x$it" })
    changedSlug = true
    val movedAndRenamed = source.getMangaUpdate(manga, history, true, true)
    check(hits.takeLast(2) == listOf(true, false)) { "An older, renamed chapter was mistaken for a new one" }
    check(movedAndRenamed.chapters.map { it.url } == reordered.chapters.map { it.url })
    check(source.getChapterUrl(movedAndRenamed.chapters.first()) == "$SITE/title/ab12-renamed/chapter/x95")
    missing = true
    rejects { source.getMangaUpdate(manga, history, false, true) }
    check(source.getMangaUpdate(manga, emptyList(), true, true).chapters.isEmpty())
    returned = "/title/wrong-example"
    rejects { source.getMangaUpdate(manga, history, false, true) }
    rejects { source.getMangaUpdate(manga, history, true, false) }
    rejects { source.getSearchManga(1, SITE + path, FilterList()) }
    returned = "/title/ab12-renamed"
    val renamed = source.getMangaUpdate(manga, history, true, false)
    check(renamed.manga.url == manga.url && renamed.chapters === history)
}

private suspend fun checkRenamedManga() {
    var canonical = path
    var incremental = false
    val requests = mutableListOf<String>()
    val source = MangaFire(Edition.EN, Browser { url, options ->
        requests.add(url)
        if (options.getString("action") == "reader") {
            check(SITE + options.getString("path") == url)
            return@Browser JSONObject().put("pages", JSONArray().put(pageBase + "1.webp"))
        }
        val payload = JSONObject().put("info", JSONObject().put("title", "Named").put("url", canonical))
        if (options.optBoolean("chapters")) {
            val rows = JSONArray()
            for (n in 0 until if (incremental) 20 else 44) {
                val chapter = "$canonical/chapter/reader$n"
                if (incremental) check(options.getJSONArray("previous").getString(n) == chapter)
                // Two releases of every number, identified by their links.
                rows.put(JSONObject().put("url", chapter).put("number", "Ch. " + (22 - n / 2))
                    .put("official", n % 2 == 0).put("date", "2 hours ago"))
            }
            payload.put("chapters", rows).put("resume", if (incremental) 20 else 0)
        }
        payload
    })
    val manga = SManga.create().apply { url = path + COVER_VARIANT; title = "Named" }
    val first = source.getMangaUpdate(manga, emptyList(), true, true)
    val ids = first.chapters.map { it.url }
    canonical = "/title/ab12-renamed"
    val updated = source.getMangaUpdate(first.manga, first.chapters, true, true)
    check(updated.manga.url == manga.url && updated.chapters.map { it.url } == ids) { "A slug change replaced the saved release URLs" }
    check(first.chapters.map { it.url } == ids && source.getMangaUrl(first.manga) == SITE + path)
    check(source.getMangaUrl(updated.manga) == SITE + canonical)
    check(updated.chapters.map { it.date_upload } == first.chapters.map { it.date_upload })
    check(updated.chapters.take(2).map { it.scanlator } == listOf("official", "unofficial"))
    check(source.getChapterUrl(updated.chapters.last()) == "$SITE$canonical/chapter/reader43")
    source.getPageList(updated.chapters[17])
    check(requests.last() == "$SITE$canonical/chapter/reader17")
    incremental = true
    val fast = source.getMangaUpdate(updated.manga, updated.chapters, false, true)
    check(requests.last() == SITE + canonical && fast.chapters.map { it.url } == ids)
    check(source.getChapterUrl(fast.chapters[1]) == "$SITE$canonical/chapter/reader1")
    incremental = false
    canonical = path
    val original = source.getMangaUpdate(updated.manga, fast.chapters, true, true)
    check(original.chapters.map { it.url } == ids && original.manga.url == manga.url)
    check(source.getMangaUrl(original.manga) == SITE + path && source.getChapterUrl(original.chapters.first()) == SITE + ids.first())
    println("Passed renamed series, stable release identities, separate editions and live reader addresses.")
}

private suspend fun checkSettings(app: Application, factory: SourceFactory) {
    val playback = Playback()
    val source = MangaFire(Edition.EN, playback)
    fun screen(source: ConfigurableSource): PreferenceScreen {
        val screen = PreferenceScreen(app)
        screen.sharedPreferences = app.getSharedPreferences(source.getPreferenceKey(), 0)
        source.setupPreferenceScreen(screen)
        return screen
    }
    val controls = screen(source).preferences.associateBy { it.key }
    check(controls.size == 8 && controls.values.all { it.isVisible && it.title.isNotBlank() && it.summary.isNotBlank() })
    val rating = controls.getValue("content_rating") as ListPreference
    check(rating.entries.size == 7 && rating.entryValues.size == rating.entries.size)
    check(rating.currentValue == ALL_RATINGS)
    check(controls.values.filterIsInstance<SwitchPreferenceCompat>().size == 7)
    fun change(key: String, value: Any) {
        val pref = controls.getValue(key)
        check(pref.callChangeListener(value))
        pref.saveNewValue(value)
        check(pref.currentValue == value)
    }
    check(controls.getValue("merge_duplicates").currentValue == false)
    check(controls.getValue("merge_title_variants").currentValue == false)
    check(controls.getValue("prefer_volumes").currentValue == false)
    check(controls.getValue("fast_refresh").currentValue == true)
    check(controls.getValue("targeted_search").currentValue == true)
    check(controls.getValue("show_aliases").currentValue == false)
    change("content_rating", "pornographic")
    val reloaded = factory.createSources()
    check(reloaded.all { it is ConfigurableSource })
    val english = reloaded.single { it.lang == "en" } as ConfigurableSource
    val french = reloaded.single { it.lang == "fr" } as ConfigurableSource
    check(screen(english).preferences.first().currentValue == "pornographic")
    check(screen(french).preferences.first().currentValue == ALL_RATINGS)
    check(english.getFilterList().filterIsInstance<ContentRating>().single().state == 5)
    check(french.getFilterList().filterIsInstance<ContentRating>().single().state == 0)
    source.getPopularManga(1)
    source.getLatestUpdates(1)
    source.getSearchManga(1, "A query", FilterList())
    source.getSearchManga(1, "A query", source.getFilterList())
    check(playback.requests.size == 4 && playback.requests.all {
        it.first.toHttpUrl().queryParameter("content_rating") == "pornographic"
    })
    val once = source.getFilterList()
    once.filterIsInstance<ContentRating>().single().state = 2
    source.getSearchManga(1, "A query", once)
    check(playback.requests.last().first.toHttpUrl().queryParameter("content_rating") == "safe")
    check(rating.currentValue == "pornographic")
    change("content_rating", ALL_RATINGS)
    change("targeted_search", false)
    val count = playback.requests.size
    source.getSearchManga(1, "No match", FilterList())
    check(playback.requests.size == count + 1)
    change("targeted_search", true)
    val manga = SManga.create().apply { url = path; title = "Example" }
    change("show_aliases", true)
    source.getMangaUpdate(manga, emptyList(), true, false)
    check(playback.requests.last().second.optBoolean("showAliases"))
    check(!screen(french).preferences.single { it.key == "show_aliases" }.currentValue.equals(true))
    change("show_aliases", false)
    val first = source.getMangaUpdate(manga, emptyList(), true, true)
    check(!playback.requests.last().second.getBoolean("mergeDuplicates"))
    change("merge_duplicates", true)
    val merged = source.getMangaUpdate(manga, first.chapters, false, true)
    check(!playback.requests.last().second.has("previous"))
    check(playback.requests.last().second.getBoolean("mergeDuplicates"))
    source.getMangaUpdate(manga, merged.chapters, true, true)
    check(playback.requests.last().second.has("previous"))
    change("fast_refresh", false)
    source.getMangaUpdate(manga, merged.chapters, true, true)
    check(!playback.requests.last().second.has("previous"))
    change("fast_refresh", true)
    change("prefer_official", true)
    val official = source.getMangaUpdate(manga, merged.chapters, false, true)
    check(!playback.requests.last().second.has("previous") && playback.requests.last().second.getBoolean("preferOfficial"))
    change("prefer_volumes", true)
    val volumes = source.getMangaUpdate(manga, official.chapters, false, true)
    check(!playback.requests.last().second.has("previous") && playback.requests.last().second.getBoolean("preferVolumes"))
    change("prefer_volumes", false)
    change("merge_duplicates", false)
    change("prefer_official", false)
    source.getMangaUpdate(manga, volumes.chapters, false, true)
    check(!playback.requests.last().second.has("previous"))
}

private suspend fun checkMergedAddresses() {
    // An edition can redirect while the old link still exists and retire it
    // later. The next refresh should start at the verified destination.
    for (other in listOf("cd34", "ab12")) {
        val original = listOf("/title/ab12-river", "/title/$other-river-official")
        val renamed = listOf("/title/ab12-brook", "/title/$other-brook-official")
        val book = SManga.create().apply {
            url = original.joinToString("|", prefix = "merged:")
            title = "River"
            memo = JsonObject(mapOf("host" to JsonPrimitive("preserve")))
        }
        var allowed = original
        var redirects = renamed
        val visits = mutableListOf<String>()
        val source = MangaFire(Edition.EN, Browser { url, _ ->
            val address = url.removePrefix(SITE)
            visits.add(address)
            val index = allowed.indexOf(address)
            if (index < 0) throw IOException("Retired edition link")
            val title = if (index == 0) "River" else "River (Official)"
            JSONObject().put("info", JSONObject().put("url", redirects[index]).put("title", title))
        })
        val moved = source.getMangaUpdate(book, emptyList(), true, false).manga
        check(moved.url == book.url && source.getMangaUrl(book) == SITE + original.first())
        check(source.getMangaUrl(moved) == SITE + renamed.first()) { "WebView still opens a retired edition" }
        check(moved.memo["host"] == book.memo["host"])
        allowed = renamed
        redirects = original
        val restored = source.getMangaUpdate(moved, emptyList(), true, false).manga
        check(restored.url == book.url && source.getMangaUrl(restored) == SITE + original.first())
        check(restored.memo == book.memo && visits == original + renamed)
        // A stored navigation hint must never change the series ID or
        // cause an off-site visit, even after restoring an older backup.
        for (invalid in listOf("https://example.invalid/title/ab12-river", "/title/z99-river",
            "/title/ab12-river/chapter/1", "/title/ab12-river?extra=1", original.last())) {
            val hint = JsonObject(mapOf(original.first() to JsonPrimitive(invalid)))
            restored.memo = JsonObject(mapOf("mangafireweb.currentEditions" to hint))
            check(source.getMangaUrl(restored) == SITE + original.first())
        }
        if (other == "ab12") {
            // Different editions can share the title ID. A redirect to a
            // sibling must never silently turn two editions into one.
            allowed = original
            redirects = listOf(renamed[0], renamed[0])
            rejects { source.getMangaUpdate(book, emptyList(), true, false) }
            redirects = original.reversed()
            rejects { source.getMangaUpdate(book, emptyList(), true, false) }
        }
    }
}

private suspend fun checkRenamedEditions() {
    // Two editions can use the same release IDs. A chapter first seen after
    // the first redirect must keep its address through the next rename.
    for (other in listOf("cd34", "ab12")) {
        val original = listOf("/title/ab12-main", "/title/$other-extra")
        val title = SManga.create().apply {
            url = original.joinToString("|", prefix = "merged:")
            this.title = "River"
        }
        var revision = 0
        var omitFirst = false
        val counts = mutableMapOf<Int, Int>()
        fun current(i: Int) = original[i] + if (revision == 0) "" else "-v$revision"
        val source = MangaFire(Edition.EN, Browser { url, options ->
            val i = original.indices.single { url.startsWith(SITE + original[it]) }
            val name = if (i == 0) "River (Official)" else "River (Uncensored)"
            val info = JSONObject().put("title", name).put("url", current(i))
            val rows = JSONArray()
            if (options.getBoolean("chapters")) {
                counts[i] = options.getInt("savedCount")
                if (!omitFirst || i != 0) {
                    for (n in 0..minOf(1, revision)) {
                        rows.put(JSONObject().put("url", current(i) + "/chapter/r$n")
                            .put("number", n.toString()).put("official", true).put("date", "2 hours ago"))
                    }
                }
            }
            JSONObject().put("info", info).put("chapters", rows)
        })
        val first = source.getMangaUpdate(title, emptyList(), true, true)
        revision = 1
        val added = source.getMangaUpdate(first.manga, first.chapters, true, true)
        val ids = original.indices.flatMap { listOf(original[it] + "/chapter/r0", current(it) + "/chapter/r1") }
        check(added.chapters.map { it.url } == ids)
        check(counts == mapOf(0 to 1, 1 to 1))
        val savedDates = added.chapters.map { it.date_upload }
        // Prior versions kept the latest link on r0 but no edition marker
        // on r1. The two original links are evidence for their new siblings.
        val legacy = added.chapters.map { row ->
            if (row.url.endsWith("/r0")) row else SChapter.create().apply {
                url = row.url
                name = row.name
                date_upload = row.date_upload
            }
        }
        revision = 2
        val upgraded = source.getMangaUpdate(added.manga, legacy, true, true)
        check(upgraded.chapters.map { it.url } == ids)
        check(counts == mapOf(0 to 2, 1 to 2))
        val moved = source.getMangaUpdate(added.manga, added.chapters, false, true)
        check(moved.chapters.map { it.url } == ids) { "A second rename replaced a merged release for $other" }
        check(counts == mapOf(0 to 2, 1 to 2))
        check(moved.chapters.map { it.date_upload } == savedDates)
        check(moved.chapters.map { it.scanlator } == added.chapters.map { it.scanlator })
        check(moved.chapters.map(source::getChapterUrl) ==
            original.indices.flatMap { i -> (0..1).map { SITE + current(i) + "/chapter/r$it" } })
        check(source.getChapterUrl(added.chapters[1]) == SITE + ids[1])
        omitFirst = true
        rejects { source.getMangaUpdate(moved.manga, moved.chapters.filter { it.url.endsWith("/r1") }, true, true) }
        omitFirst = false
        revision = 0
        val returned = source.getMangaUpdate(moved.manga, moved.chapters, true, true)
        check(returned.manga.url == title.url && returned.chapters.map { it.url } == ids.filter { it.endsWith("/r0") })
    }
}

private suspend fun checkTitleMerge(app: Application) {
    val official = JSONObject().put("title", "Example (Official)").put("url", "/title/ab12-official")
        .put("cover", cover)
    val uncensored = JSONObject().put("title", "Example (Official Uncensored)").put("url", "/title/ab12-uncensored")
        .put("cover", cover)
    var partial = false
    val browser = Browser { url, options ->
        check(options.getString("flag") == "gb" && options.getString("language") == "English")
        when (options.getString("action")) {
            "catalog" -> JSONObject().put("items", JSONArray().put(official).put(uncensored)).put("next", false)
            "series" -> {
                val info = if (url.contains("uncensored")) uncensored else official
                val chapters = JSONArray()
                    .put(JSONObject().put("url", info.getString("url") + "/chapter/one")
                        .put("number", "1").put("date", "Jan 1, 2025").put("official", true))
                    .put(JSONObject().put("url", info.getString("url") + "/chapter/two")
                        .put("number", "2").put("date", "Jan 2, 2025").put("official", false))
                JSONObject().put("info", info).put("chapters", if (partial && info === official) JSONArray() else chapters)
                    .put("resume", 0)
            }
            else -> error("Unexpected action")
        }
    }
    app.getSharedPreferences(MangaFire(Edition.EN, browser).getPreferenceKey(), 0).edit()
        .putBoolean("merge_title_variants", true).apply()
    val source = MangaFire(Edition.EN, browser)
    val found = source.getSearchManga(1, "Example", FilterList())
    check(found.mangas.size == 1 && found.mangas.single().url == "merged:/title/ab12-official|/title/ab12-uncensored")
    val update = source.getMangaUpdate(found.mangas.single(), emptyList(), true, true)
    check(update.chapters.size == 4)
    check(update.chapters.any { it.scanlator == "official" })
    check(update.chapters.any { it.scanlator == "official · uncensored" })
    val replacement = cover.replace("example.webp", "new.webp")
    val revised = "$cover&revision=2"
    official.put("cover", replacement)
    uncensored.put("cover", revised)
    val renewed = source.getMangaUpdate(update.manga, update.chapters, true, false)
    check(renewed.manga.thumbnail_url == revised && renewed.chapters === update.chapters)
    uncensored.remove("cover")
    val changed = source.getMangaUpdate(renewed.manga, update.chapters, true, false)
    check(changed.manga.thumbnail_url == replacement && update.manga.thumbnail_url == cover)
    official.put("cover", "https://invalid.example/unrelated.webp")
    check(source.getMangaUpdate(changed.manga, emptyList(), true, false).manga.thumbnail_url == replacement)
    val single = SManga.create().apply { url = official.getString("url"); title = "Example"; thumbnail_url = cover }
    check(source.getMangaUpdate(single, emptyList(), true, false).manga.thumbnail_url == cover)
    single.thumbnail_url = "https://invalid.example/saved.webp"
    check(source.getMangaUpdate(single, emptyList(), true, false).manga.thumbnail_url == null)
    official.put("cover", cover)
    uncensored.put("cover", cover)
    partial = true
    rejects { source.getMangaUpdate(found.mangas.single(), update.chapters, true, true) }
    for ((one, two) in listOf("Example" to "Example", "Example" to "Example! (Official)",
        "Example" to "Example (The Official Guide)", "Example" to "Example (Official Release)")) {
        official.put("title", one)
        uncensored.put("title", two)
        val separate = source.getSearchManga(1, "Example", FilterList())
        check(separate.mangas.size == 2 && separate.mangas.none { it.url.startsWith("merged:") })
    }
    app.getSharedPreferences(source.getPreferenceKey(), 0).edit().putBoolean("merge_title_variants", false).apply()
}

fun main(args: Array<String>) = runBlocking {
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    Injekt.addSingleton(NetworkHelper())
    val app = Application()
    Injekt.addSingleton(app)
    val className = "eu.kanade.tachiyomi.extension.all.mangafireweb.MangaFireFactory"
    val clazz = Class.forName(className)
    check(File(requireNotNull(clazz.protectionDomain).codeSource.location.toURI()).canonicalFile == File(args.single()).canonicalFile)
    val factory = clazz.getDeclaredConstructor().newInstance() as SourceFactory
    val sources = factory.createSources()
    check(sources.size == 7 && sources.all { it is HttpSource && it.supportsLatest })
    check(sources.map { it.lang }.toSet() == setOf("en", "es", "es-419", "ja", "pt", "pt-BR", "fr"))
    check(sources.map { it.id }.distinct().size == sources.size)
    check(sources.map { it.id } == factory.createSources().map { it.id })
    check(sources.all { it.name == "MangaFire Web" })
    val store = JSONArray(File("index.min.json").readText())
    val listing = (0 until store.length()).map { store.getJSONObject(it) }
        .single { it.getString("pkg") == "eu.kanade.tachiyomi.extension.all.mangafireweb" }
        .getJSONArray("sources")
    check(listing.length() == sources.size)
    repeat(listing.length()) { i ->
        val advertised = listing.getJSONObject(i)
        val source = sources.single { it.lang == advertised.getString("lang") } as HttpSource
        check(source.id == advertised.getString("id").toLong()) { "Repository ID differs for ${source.lang}" }
        check(source.name == advertised.getString("name") && source.baseUrl == advertised.getString("baseUrl"))
    }
    check(sources.all { it.getFilterList().last().name == "MangaFire Web $BUILD_VERSION" })
    check(File(args.single()).name.endsWith("-v$BUILD_VERSION.jar"))
    println("Loaded the signed JAR against Tachimanga's HttpSource. All seven source IDs match the repository.")

    val english = sources.single { it.lang == "en" }
    val sample = JSONObject().put("url", path).put("title", "Example").put("cover", cover)
    val response = JSONObject().put("state", "done").put("items", JSONArray().put(sample)).put("next", false)
    WebView.replies.add("null")
    WebView.replies.add("ready")
    WebView.replies.add("""{"state":"wait","progress":"catalog"}""")
    WebView.replies.add(JSONObject.quote(response.toString()))
    val returned = english.getPopularManga(1)
    check(returned.mangas.single().title == "Example" && !returned.hasNextPage)
    check(WebView.visited.single().contains("languages=en"))
    check(WebView.scripts.size == 4 && WebView.scripts[2].contains("function makeMangaFireReader("))
    check(WebView.scripts.take(2) == listOf(READY, READY) && WebView.scripts.last() == NEXT_STEP)
    check(WebView.destroyed == 1)
    WebView.replies.add(JSONObject.quote("ready"))
    WebView.replies.add("""{"state":"error","message":"Site error"}""")
    rejects { english.getLatestUpdates(1) }
    check(WebView.destroyed == 2)
    check(withTimeoutOrNull(450) { english.getLatestUpdates(1) } == null)
    check(WebView.destroyed == 3)
    WebView.replies.add("ready")
    WebView.replies.add(response.toString())
    check(english.getLatestUpdates(1).mangas.single().title == "Example" && WebView.destroyed == 4)
    println("Passed simulated WebView creation, polling, error, cancellation, recovery and cleanup.")
    check(pollDelay(1, 0) == 35L && pollDelay(45, 50) == 45L && pollDelay(45, 5100) == 400L)
    checkQueues()
    checkConcurrentSearch(english as HttpSource, path)
    checkShortChapterList(english)
    println("Passed simultaneous reading, chapter refresh, bounded search concurrency and queued cancellation.")
    checkMangaFireBrowser(english)
    println("Passed signed MangaFire WebView integration, delayed navigation, language, redirects and saved history.")
    checkMigrationSearch()
    println("Passed bulk-search defaults, ranking, edition tags, targeted fallback and safe-filter isolation.")
    checkSettings(app, factory)
    println("Passed eight host settings, preference save/reload, per-language isolation and chapter history invalidation.")
    checkTitleMerge(app)
    println("Passed MangaFire title-variant merging with selectable edition labels.")
    checkRefreshGuards()
    checkRenamedManga()
    checkRenamedEditions()
    checkMergedAddresses()
    println("Passed reordered history fallback, relative dates, saved release protection and series identity checks.")

    val playback = Playback()
    val source: HttpSource = MangaFire(Edition.EN, playback)
    val page = source.getPopularManga(1)
    check(page.hasNextPage && page.mangas.single().thumbnail_url == cover)
    check(playback.requests.last().first.toHttpUrl().queryParameter("sort") == "views_30d:desc")
    source.getLatestUpdates(2)
    val latest = playback.requests.last().first.toHttpUrl()
    check(latest.queryParameter("languages") == "en" && latest.queryParameter("page") == "2")
    check(latest.queryParameter("content_rating") == ALL_RATINGS && latest.queryParameter("sort") == null)
    val filters = source.getFilterList()
    filters.tag("Genres", "Action")
    source.getSearchManga(1, "T + A & 日本語?", filters)
    val url = playback.requests.last().first.toHttpUrl()
    check(url.queryParameter("keyword") == "T + A & 日本語?")
    check(url.queryParameter("genres_in") == "1" && url.queryParameter("sort") == "relevance:desc")
    check(url.queryParameter("content_rating") == "safe,suggestive,erotica,pornographic")
    val richFilters = source.getFilterList()
    richFilters.filterIsInstance<ContentRating>().single().state = 5
    richFilters.tag("Genres", "Adult")
    richFilters.choose("Types", "Manhwa")
    richFilters.choose("Status", "Releasing")
    richFilters.filterIsInstance<YearFrom>().single().state = "2020"
    richFilters.filterIsInstance<YearTo>().single().state = "2024"
    richFilters.filterIsInstance<MinChapters>().single().state = "10"
    richFilters.filterIsInstance<MaxChapters>().single().state = "100"
    richFilters.filterIsInstance<Order>().single().state = 5
    source.getSearchManga(1, "adult", richFilters)
    val richUrl = playback.requests.last().first.toHttpUrl()
    check(richUrl.queryParameter("content_rating") == "pornographic")
    check(richUrl.queryParameter("genres_in") == "268929")
    check(richUrl.queryParameter("types") == "manhwa")
    check(richUrl.queryParameter("statuses") == "releasing")
    check(richUrl.queryParameter("year_from") == "2020" && richUrl.queryParameter("year_to") == "2024")
    check(richUrl.queryParameter("min_chap") == "10" && richUrl.queryParameter("max_chap") == "100")
    check(richUrl.queryParameter("sort") == "year:desc")
    richFilters.filterIsInstance<Order>().single().state = 2
    source.getSearchManga(1, "Example", richFilters)
    check(playback.requests.last().first.toHttpUrl().queryParameter("sort") == null)
    val beforeInvalid = playback.requests.size
    for (years in listOf("0", "10000", "2025", "invalid")) {
        richFilters.filterIsInstance<YearFrom>().single().state = years
        rejects { source.getSearchManga(1, "Example", richFilters) }
    }
    richFilters.filterIsInstance<YearFrom>().single().state = "2021"
    for (value in listOf("-1", "101", "1.5", "2147483648")) {
        richFilters.filterIsInstance<MinChapters>().single().state = value
        rejects { source.getSearchManga(1, "Example", richFilters) }
    }
    for (bad in listOf("https://mangafire.to.evil.invalid/title/a?private=1", "http://mangafire.to$path",
        "https://mangafire.to@evil.invalid$path", "https://mangafire.to/title/a-%2Fwrong",
        "https://mangafire.to/other/../title/ab12-example", "https://mangafire.to/browse?unknown=1")) {
        check(source.getSearchManga(1, bad, FilterList()).mangas.isEmpty())
    }
    check(playback.requests.size == beforeInvalid)
    advancedSearch(source, playback)
    val direct = source.getSearchManga(1, "$SITE$path/chapter/abc0?x=3#page", FilterList())
    val manga = direct.mangas.single()
    check(!direct.hasNextPage && manga.initialized && manga.url == "$path?mf_cover=1.6.13")
    check(source.getMangaUrl(manga) == "$SITE$path" && manga.artist == "Artist")
    check(manga.status == SManga.ONGOING && manga.genre == "Drama, Adventure")
    check(manga.title == "Example" && manga.author == "Someone" && manga.thumbnail_url == cover)
    println("Passed catalog, filters, UTF-8 search, direct links and series mapping.")

    val full = source.getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = true)
    val first = full.chapters.first()
    check(full.chapters.size == 41 && first.scanlator == "official" && first.chapter_number == 39.5f)
    check(full.chapters[1].scanlator == "unofficial" && full.chapters[1].chapter_number == first.chapter_number)
    check(full.chapters.last().chapter_number == 1f && first.name == "Vol 1 – Ch. 39.5 – Opening")
    check(source.getChapterUrl(first) == "$SITE$path/chapter/abc0")
    playback.resume = 20
    val update = source.getMangaUpdate(manga, full.chapters, fetchDetails = false, fetchChapters = true)
    check(playback.requests.last().second.getJSONArray("previous").length() == 41)
    check(update.chapters.map { it.url } == full.chapters.map { it.url })
    check(update.manga === manga && update.chapters.last() === full.chapters.last())
    val combined = source.getMangaUpdate(manga, full.chapters, fetchDetails = true, fetchChapters = true)
    check(playback.requests.last().second.getInt("previousCount") == 41 && combined.chapters.size == 41)
    check(combined.manga.initialized && combined.manga !== manga)
    val checked = requireNotNull(full.chapters.checkedAt(Edition.EN, path, System.currentTimeMillis()))
    check(combined.chapters.checkedAt(Edition.EN, path, checked + 1000) == checked)
    check(full.chapters.checkedAt(Edition.EN, path, checked + 86_400_000L) == null)
    check(full.chapters.checkedAt(Edition.FR, path, checked) == null)
    check(full.chapters.checkedAt(Edition.EN, "/title/different", checked) == null)
    check(full.chapters.drop(1).checkedAt(Edition.EN, path, checked) == null)
    check(full.chapters.dropLast(1).checkedAt(Edition.EN, path, checked) == null)
    val changed = full.chapters.toMutableList()
    changed[5] = full.chapters[6]
    check(changed.checkedAt(Edition.EN, path, checked) == null)
    rejects { source.getMangaUpdate(manga, changed, true, true) }
    check(!playback.requests.last().second.has("previous"))
    playback.resume = 0
    val expired = full.chapters.markComplete(Edition.EN, checked - 86_400_000L)
    check(source.getMangaUpdate(manga, expired, false, true).chapters.size == 41)
    check(!playback.requests.last().second.has("previous"))
    val infoOnly = source.getMangaUpdate(manga, full.chapters, fetchDetails = true, fetchChapters = false)
    check(infoOnly.chapters === full.chapters)
    val count = playback.requests.size
    source.getMangaUpdate(manga, full.chapters, fetchDetails = false, fetchChapters = false)
    check(playback.requests.size == count)
    println("Passed full and incremental updates, duplicate numbers, metadata-only and no-op updates.")

    val pages = source.getPageList(first)
    check(pages.size == 97 && pages.indices.all { pages[it].index == it && pages[it].imageUrl == "$pageBase${it + 1}.webp" })
    check(source.javaClass.declaredMethods.none { it.name == "imageRequest" })
    check(source.client.interceptors.isEmpty() && source.client.networkInterceptors.isEmpty())
    val method = HttpSource::class.java.getDeclaredMethod("imageRequest", Page::class.java).apply { isAccessible = true }
    val request = method.invoke(source, pages.last()) as Request
    check(request.headers == source.headers && request.method == "GET")
    check(request.header("Referer") == "$SITE/" && request.url.toString() == "${pageBase}97.webp")
    println("Passed ordered, zero-based pages and image request headers.")

    val now = 1767225600000L // 2026-01-01 UTC
    val dates = ChapterDates(now)
    fun date(label: String) = dates.read(label, "example")
    check(date("Yesterday") == now - 86400000L)
    check(date("10 min ago") == now - 600000L)
    check(date("2 hr ago") == now - 7200000L)
    check(date("2h ago") == now - 7200000L)
    check(date("Dec 31") == now - 86400000L)
    check(date("Dec 31, 2025") == now - 86400000L)
    check(date("December 31, 2025") == now - 86400000L)
    check(date("2025-12-31T12:34:56Z") == now - 86400000L)
    check(date("unknown") == 0L)
    check(date("Feb 29") == 0L)
    check(ChapterDates(1709251200000L).read("Feb 29", "test") == 1709164800000L)
    val example = JSONObject().put("state", "done").put("name", "星 → 音")
    for (message in listOf(example.toString(), JSONObject.quote(example.toString()))) {
        check(readResult(message)?.getString("name") == "星 → 音")
    }
    check(readResult("null") == null)
    check(seriesPath("https://mangafire.to.example/title/x") == null)
    check(seriesPath("https://mangafire.to@evil.invalid/title/x") == null)
    for (segment in listOf(".", "..", "%2e", "%2E", "%5c", "%5C", "%2f", "%2F", "|", "\\", "\t", "\u0000", " ")) {
        check(unsafePath("/a/$segment") && unsafePath("/a/$segment/"))
        check(seriesPath("$SITE/title/a-$segment/../title/x") == null)
        check(seriesPath("$SITE/title/x?q=$segment") == "/title/x")
    }
    for (ok in listOf("/a/%", "/a/%2", "/a/.one", "/a/..two", "/a/.../", "/a/3.5/", "/a/%C3%A9/")) {
        check(!unsafePath(ok))
    }
    for (bad in listOf("file:///data", "https://mfcdn.nl.evil.invalid/a", "https://127.0.0.1/x", "http://s.mfcdn.nl/p",
        "https://mangafire.to/?mf_cover=1.6.13", "https://mfcdn.nl/", "https://mfcdn.nl/placeholder.jpg")) {
        check(assetUrl(bad) == null)
    }
    playback.invalidImage = true
    rejects { source.getPageList(first) }
    rejects { source.getPageList(SChapter.create().apply { this.url = "https://example.com/" }) }
    playback.invalidChapter = true
    rejects { source.getMangaUpdate(manga, emptyList(), true, true) }
    println("Passed date parsing, both WebView result encodings and invalid URL rejection.")
}
