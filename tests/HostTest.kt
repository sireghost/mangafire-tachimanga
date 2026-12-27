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
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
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
    check(controls.size == 7 && controls.values.all { it.isVisible && it.title.isNotBlank() && it.summary.isNotBlank() })
    val rating = controls.getValue("content_rating") as ListPreference
    check(rating.entries.size == 7 && rating.entryValues.size == rating.entries.size)
    check(rating.currentValue == ALL_RATINGS)
    check(controls.values.filterIsInstance<SwitchPreferenceCompat>().size == 6)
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

private suspend fun checkTitleMerge(app: Application) {
    val official = JSONObject().put("title", "Example (Official)").put("url", "/title/ab12-official")
        .put("cover", cover)
    val uncensored = JSONObject().put("title", "Example (Official Uncensored)").put("url", "/title/ab12-uncensored")
        .put("cover", cover)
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
                JSONObject().put("info", info).put("chapters", chapters).put("resume", 0)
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
    println("Passed simultaneous reading, chapter refresh, bounded search concurrency and queued cancellation.")
    checkMigrationSearch()
    println("Passed bulk-search defaults, ranking, edition tags, targeted fallback and safe-filter isolation.")
    checkSettings(app, factory)
    println("Passed six host settings, preference save/reload, per-language isolation and chapter history invalidation.")
    checkTitleMerge(app)
    println("Passed MangaFire title-variant merging with selectable edition labels.")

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
    filters.filterIsInstance<Genre>().single().state = 1
    source.getSearchManga(1, "T + A & 日本語?", filters)
    val url = playback.requests.last().first.toHttpUrl()
    check(url.queryParameter("keyword") == "T + A & 日本語?")
    check(url.queryParameter("genres_in") == "1" && url.queryParameter("sort") == "relevance:desc")
    check(url.queryParameter("content_rating") == "safe,suggestive,erotica,pornographic")
    val richFilters = source.getFilterList()
    richFilters.filterIsInstance<ContentRating>().single().state = 5
    richFilters.filterIsInstance<Genre>().single().state = 2
    richFilters.filterIsInstance<MangaType>().single().state = 2
    richFilters.filterIsInstance<ReleaseStatus>().single().state = 1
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
    val method = source.javaClass.getDeclaredMethod("imageRequest", Page::class.java).apply { isAccessible = true }
    val request = method.invoke(source, pages.last()) as Request
    check(request.header("Referer") == "$SITE/" && request.url.toString() == "${pageBase}97.webp")
    println("Passed ordered, zero-based pages and image request headers.")

    val now = 1767225600000L // 2026-01-01 UTC
    check(parseDate("Yesterday", now) == now - 86400000L)
    check(parseDate("10 min ago", now) == now - 600000L)
    check(parseDate("2 hr ago", now) == now - 7200000L)
    check(parseDate("Dec 31", now) == now - 86400000L)
    check(parseDate("Dec 31, 2025", now) == now - 86400000L)
    check(parseDate("unknown", now) == 0L)
    val example = JSONObject().put("state", "done").put("name", "星 → 音")
    for (message in listOf(example.toString(), JSONObject.quote(example.toString()))) {
        check(readResult(message)?.getString("name") == "星 → 音")
    }
    check(readResult("null") == null)
    check(seriesPath("https://mangafire.to.example/title/x") == null)
    check(seriesPath("https://mangafire.to@evil.invalid/title/x") == null)
    for (bad in listOf("file:///data", "https://mfcdn.nl.evil.invalid/a", "https://127.0.0.1/x", "http://s.mfcdn.nl/p")) {
        check(assetUrl(bad) == null)
    }
    playback.invalidImage = true
    rejects { source.getPageList(first) }
    rejects { source.getPageList(SChapter.create().apply { this.url = "https://example.com/" }) }
    playback.invalidChapter = true
    rejects { source.getMangaUpdate(manga, emptyList(), true, true) }
    println("Passed date parsing, both WebView result encodings and invalid URL rejection.")
}
