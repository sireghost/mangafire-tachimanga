package test.mangafireweb

import android.app.Application
import android.webkit.WebView
import eu.kanade.tachiyomi.extension.all.mangafireweb.*
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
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
private const val cover = "https://mfcdn.nl/images/poster/example.webp?mf_cover=1.6.5"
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

fun main(args: Array<String>) = runBlocking {
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    Injekt.addSingleton(NetworkHelper())
    Injekt.addSingleton(Application())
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
    println("Loaded the signed JAR against Tachimanga's HttpSource. Seven distinct, stable source IDs.")

    val english = sources.single { it.lang == "en" }
    val sample = JSONObject().put("url", path).put("title", "Example").put("cover", cover)
    val response = JSONObject().put("state", "done").put("items", JSONArray().put(sample)).put("next", false)
    WebView.replies.add("null")
    WebView.replies.add("""{"state":"wait","progress":"catalog"}""")
    WebView.replies.add(JSONObject.quote(response.toString()))
    val returned = english.getPopularManga(1)
    check(returned.mangas.single().title == "Example" && !returned.hasNextPage)
    check(WebView.visited.single().contains("languages=en"))
    check(WebView.scripts.size == 3 && WebView.scripts.first().contains("function makeMangaFireReader("))
    check(WebView.scripts[0] == WebView.scripts[1] && WebView.scripts.last() == NEXT_STEP)
    check(WebView.destroyed == 1)
    WebView.replies.add("""{"state":"error","message":"Site error"}""")
    rejects { english.getLatestUpdates(1) }
    check(WebView.destroyed == 2)
    check(withTimeoutOrNull(450) { english.getLatestUpdates(1) } == null)
    check(WebView.destroyed == 3)
    WebView.replies.add(response.toString())
    check(english.getLatestUpdates(1).mangas.single().title == "Example" && WebView.destroyed == 4)
    println("Passed simulated WebView creation, polling, error, cancellation, recovery and cleanup.")

    val playback = Playback()
    val source: HttpSource = MangaFire(Edition.EN, playback)
    val page = source.getPopularManga(1)
    check(page.hasNextPage && page.mangas.single().thumbnail_url == cover)
    check(playback.requests.last().first.toHttpUrl().queryParameter("sort") == "views_30d:desc")
    source.getLatestUpdates(2)
    check(playback.requests.last().first == "$SITE/browse?languages=en&page=2")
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
    check(!direct.hasNextPage && manga.initialized && manga.url == "$path?mf_cover=1.6.5")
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
