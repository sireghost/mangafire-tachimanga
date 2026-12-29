package test.sites

import android.webkit.WebView
import androidx.preference.Preference
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import kotlin.math.abs

internal suspend fun toonGod(source: HttpSource, prefs: Map<String, Preference>, factory: SourceFactory) {
    val home = "https://www.toongod.org"
    check(source.getHomeUrl() == "$home/home/")
    val title = "/webtoon/winter-traveler/"
    val cover = "$home/wp-content/uploads/2021/03/winter.webp"
    val small = "$home/wp-content/uploads/2021/03/winter-193x278.webp"
    check(prefs.getValue("rating").currentValue == "all" && prefs.getValue("rank").currentValue == true)
    check(prefs.getValue("full_covers").currentValue == true && prefs.getValue("show_aliases").currentValue == false)
    TestBrowser().use { browser ->
        browser.html = fixture("toongod", "archive")
        val archive = source.getPopularManga(1)
        check(browser.current.toString() == "$home/webtoons/?m_orderby=views")
        check(archive.hasNextPage && archive.mangas.map { it.url } == listOf(title, "/webtoon/second-abbaac/"))
        check(archive.mangas.first().thumbnail_url == cover)
        browser.raw = true
        val archiveHtml = browser.html
        browser.route = { _, tick -> when (tick) {
            0 -> archiveHtml
            3 -> archiveHtml.replace("aria-current=\"page\">1", "aria-current=\"page\">2")
                .replace(">Second<", ">The next title<")
            else -> null
        } }
        check(source.getLatestUpdates(2).mangas.last().title == "The next title")
        browser.route = { _, tick -> if (tick == 0) browser.html else null }
        check(browser.current.toString() == "$home/webtoons/page/2/?m_orderby=modified")

        browser.html = fixture("toongod", "search")
        checkMadaraLinks(source, prefs, home, "webtoons", { WebView.visited.size }, { browser.current })
        val visits = WebView.visited.size
        for (term in listOf("Winter Traveler", "[18+]The Winter Wanderer (Official)", "겨울 나그네")) {
            val result = source.getSearchManga(1, term, source.getFilterList())
            check(result.mangas.map { it.title } == listOf("Winter Traveler", "Winter Star"))
            check(!result.hasNextPage && result.mangas.first().thumbnail_url == cover)
            check(browser.current.queryParameter("adult") == null)
            check(browser.current.queryParameter("post_type") == "wp-manga")
            check(browser.current.queryParameter("s") == if ("18+" in term) "The Winter Wanderer" else term)
        }
        check(WebView.visited.size == visits + 3)
        val standard = browser.html
        browser.html = standard.replace("The Winter Wanderer / 겨울 나그네", "Gyeoul nageune, 겨울 나그네")
        for (alias in listOf("Gyeoul nageune", "겨울 나그네")) {
            val result = source.getSearchManga(1, alias, FilterList())
            check(result.mangas.first().title == "Winter Traveler")
        }
        browser.html = standard
        apostrophes(browser, source, prefs, standard)
        prefs.change("rank", false)
        val unranked = source.getSearchManga(1, "The Winter Wanderer", FilterList())
        check(unranked.mangas.first().title == "Winter Star")
        prefs.change("rank", true)
        val filters = source.getFilterList()
        check(filters.filterIsInstance<Filter.Group<*>>().single { it.name == "Genres" }.state.size == 38)
        filters.select("Sort by", "Trending")
        filters.select("Content rating", "Only 18+")
        filters.choose("Genres", "Adventure", "Fantasy")
        filters.select("Match genres", "All selected")
        filters.choose("Status", "Ongoing", "Completed")
        filters.textField("Author", "A & B")
        filters.textField("Artist", "Painter + C")
        filters.textField("Release year", "2021")
        check(source.getSearchManga(1, "Winter Traveler", filters).mangas.first().title == "Winter Star")
        source.getSearchManga(2, "Winter Traveler", filters)
        val page = browser.current
        check(page.encodedPath == "/page/2/")
        check(page.queryParameter("adult") == "1" && page.queryParameter("m_orderby") == "trending")
        check(page.queryParameterValues("genre[]") == listOf("adventure", "fantasy") && page.queryParameter("op") == "1")
        check(page.queryParameterValues("status[]") == listOf("on-going", "end"))
        check(page.queryParameter("author") == "A & B" && page.queryParameter("artist") == "Painter + C")
        check(page.queryParameter("release") == "2021")
        prefs.change("rating", "0")
        prefs.change("full_covers", false)
        val reload = factory.createSources().single() as HttpSource
        val safe = reload.getSearchManga(1, "Winter Traveler", FilterList())
        check(browser.current.queryParameter("adult") == "0" && safe.mangas.first().thumbnail_url == small)
        reload.getLatestUpdates(1)
        check(browser.current.queryParameter("adult") == "0" && browser.current.queryParameter("m_orderby") == "latest")
        prefs.change("rating", "all")
        val noMatches = "<html><body><main><div class='no-results not-found'>No matches found. Try a different search...</div></main></body></html>"
        browser.html = noMatches
        val empty = source.getSearchManga(1, "Missing", FilterList())
        check(empty.mangas.isEmpty() && !empty.hasNextPage)
        val beforeFallback = WebView.visited.size
        val originalRoute = browser.route
        browser.route = { url, tick ->
            if (tick != 0) null
            else if (url.queryParameter("adult") == "1" && url.queryParameter("s") == "Missing") standard
            else noMatches
        }
        val adultFallback = source.getSearchManga(1, "Missing", FilterList())
        check(adultFallback.mangas.isNotEmpty() && browser.current.queryParameter("adult") == "1")
        check(WebView.visited.size == beforeFallback + 2)
        val populated = source.getFilterList()
        populated.choose("Genres", "Fantasy")
        val retry = source.getSearchManga(1, "Missing", populated)
        check(retry.mangas.isNotEmpty() && browser.current.queryParameter("adult") == "1" &&
            browser.current.queryParameter("genre[]") == "fantasy")
        check(WebView.visited.size == beforeFallback + 4)
        populated.select("Content rating", "Exclude 18+")
        check(source.getSearchManga(1, "Missing", populated).mangas.isEmpty())
        check(browser.current.queryParameter("adult") == "0" && WebView.visited.size == beforeFallback + 5)
        browser.route = { url, tick ->
            if (tick != 0) null
            else if (url.queryParameter("adult") == "1") {
                if (url.encodedPath == "/page/2/") standard else archiveHtml
            } else noMatches
        }
        val search = source.getFilterList()
        search.choose("Genres", "Adventure")
        check(source.getSearchManga(1, "Winter", search).hasNextPage)
        check(source.getSearchManga(2, "Winter", search).mangas.size == 2)
        check(browser.current.queryParameter("adult") == "1" && browser.current.queryParameter("genre[]") == "adventure")
        check(WebView.visited.size == beforeFallback + 8)
        search.select("Content rating", "Exclude 18+")
        check(source.getSearchManga(2, "Winter", search).mangas.isEmpty())
        check(browser.current.queryParameter("adult") == "0")
        browser.route = originalRoute
        println("Passed ToonGod navigation, multi-genre filters, alias search, persistent ratings and cover sizes.")

        browser.raw = false
        val series = fixture("toongod", "series")
        browser.html = series
        val direct = source.getSearchManga(1, "https://toongod.org/${title.trimStart('/')}chapter-7/", FilterList()).mangas.single()
        check(direct.url == title && direct.thumbnail_url == small && direct.initialized)
        check(source.getMangaUrl(direct) == home + title)
        check(direct.description == "A traveler crosses the river.\n\nWill the ice hold?")
        check(direct.author == "Writer A, Writer B" && direct.artist == "Artist C")
        check(direct.status == SManga.ONGOING && direct.genre == "Action, Adventure, Fantasy")
        prefs.change("full_covers", true)
        prefs.change("show_aliases", true)
        val before = WebView.visited.size
        val data = source.getMangaUpdate(direct, emptyList(), true, true)
        check(WebView.visited.size == before + 1)
        check(data.manga.thumbnail_url == cover && data.manga.description!!.endsWith("The Winter Wanderer\n겨울 나그네"))
        check(data.chapters.map { it.chapter_number } == listOf(7f, 6.5f, 6f, 0f))
        check(data.chapters[1].name == "Chapter 6.5 - Notice" && data.chapters[2].name == "Chapter 6 - Season 2")
        check(data.chapters.all { it.scanlator == null })
        check(abs(data.chapters.first().date_upload - (System.currentTimeMillis() - 7 * 3600000L)) < 60_000)
        check(data.chapters[1].date_upload == Instant.parse("2026-12-12T00:00:00Z").toEpochMilli())
        check(data.chapters[2].date_upload == Instant.parse("2024-05-09T00:00:00Z").toEpochMilli())
        check(data.chapters.last().date_upload == Instant.parse("2021-03-12T00:00:00Z").toEpochMilli())
        check(source.getMangaUpdate(direct, data.chapters, false, false).chapters === data.chapters)
        check(WebView.visited.size == before + 1)
        check(source.getMangaUpdate(direct, data.chapters, true, false).chapters === data.chapters)
        browser.html = series.replace("summary_image", "loading").replace("og:image", "missing")
        val withoutArt = source.getMangaUpdate(data.manga, data.chapters, true, false)
        check(withoutArt.manga.thumbnail_url == cover && withoutArt.chapters === data.chapters)
        browser.html = series.replace("/03/winter", "/03/river")
        check(source.getMangaUpdate(withoutArt.manga, data.chapters, true, false).manga.thumbnail_url ==
            cover.replace("winter", "river"))
        browser.html = series
        val statuses = mapOf(
            "Completed" to SManga.COMPLETED, "Canceled" to SManga.CANCELLED,
            "On Hold" to SManga.ON_HIATUS, "Upcoming" to SManga.UNKNOWN,
        )
        for ((label, code) in statuses) {
            browser.html = series.replace("OnGoing", label)
            val update = source.getMangaUpdate(direct, data.chapters, true, false)
            check(update.manga.status == code && update.chapters === data.chapters)
        }
        browser.html = series.replace("> 4 </div>", "> 5 </div>")
        check(withTimeoutOrNull(450) { source.getMangaUpdate(direct, data.chapters, false, true) } == null)
        check(WebView.visited.size == WebView.destroyed)
        println("Passed ToonGod chapter counts, synopsis, Korean metadata, notice labels and absolute and relative dates.")

        val chapter = data.chapters.first()
        val reader = fixture("toongod", "reader")
        browser.html = reader
        val pages = source.getPageList(chapter)
        check(browser.current.toString() == "$home${title}chapter-7/" && source.getChapterUrl(chapter) == browser.current.toString())
        check(pages.map { it.index } == listOf(0,1,2))
        check(pages.map { it.imageUrl } == listOf("001.webp","002.jpg","003.webp").map { "https://i.tngcdn.com/example/story/$it" })
        check(pages.all { source.image(it).header("Referer") == "$home/" })
        browser.html = reader.replace("i.tngcdn.com", "i.tngcdn.com.invalid")
        rejects("page 1") { source.getPageList(chapter) }
        browser.html = "<html><body><div class='chapter-login-required'></div></body></html>"
        rejects("access") { source.getPageList(chapter) }
        browser.html = "<html><head><title>429 Too Many Requests</title></head><body></body></html>"
        rejects("refused") { source.getLatestUpdates(1) }
        val count = WebView.visited.size
        rejects("invalid") { source.getPageList(SChapter.create().apply { url = "/webtoon/book/%2F/" }) }
        check(source.getSearchManga(1, "https://elsewhere.invalid/webtoon/test/", FilterList()).mangas.isEmpty())
        check(count == WebView.visited.size)
        println("Passed signed ToonGod WebView scripts through to reader requests, cancellation and error handling.")
        withTimeout(8_000) { mixedRequests(browser, source, direct, chapter) }
    }
}

private suspend fun apostrophes(browser: TestBrowser, source: HttpSource, prefs: Map<String, Preference>, html: String) {
    val original = browser.route
    val absent = "<html><body><main class='no-results'>No matches found.</main></body></html>"
    val card = html.replace("Winter Traveler", "Winter’s Traveler")
        .replace("The Winter Wanderer", "Wanderer's Winter")
    val matches = setOf("Winter’s Traveler", "Wanderer's Winter")
    val filters = source.getFilterList()
    filters.select("Content rating", "Exclude 18+")
    filters.choose("Genres", "Adventure")
    var calls = 0
    browser.route = { url, tick ->
        if (tick != 0) null else {
            calls++
            check(url.queryParameter("adult") == "0" && url.queryParameter("genre[]") == "adventure")
            if (url.queryParameter("s") in matches || url.queryParameter("s") == "Unrelated’s Book") card else absent
        }
    }
    try {
        val names = listOf("Winter's Traveler (Official)", "Wanderer’s Winter")
        for (term in names) {
            val found = source.getSearchManga(1, term, filters)
            check(found.mangas.single().title == "Winter’s Traveler" && !found.hasNextPage)
        }
        check(calls == 4)
        check(source.getSearchManga(1, "Unrelated's Book", filters).mangas.isEmpty() && calls == 6)
        check(source.getSearchManga(1, "Winter’s Traveler", filters).mangas.size == 2 && calls == 7)
        check(source.getSearchManga(1, "Missing", filters).mangas.isEmpty() && calls == 8)
        check(source.getSearchManga(2, names.first(), filters).mangas.isEmpty() && calls == 9)
        prefs.change("rank", false)
        check(source.getSearchManga(1, "Winter's Traveler", filters).mangas.isEmpty() && calls == 10)
        prefs.change("rank", true)
        filters.select("Sort by", "Most views")
        check(source.getSearchManga(1, names.first(), filters).mangas.isEmpty() && calls == 11)
    } finally {
        browser.route = original
    }
    println("Passed ToonGod straight and curly apostrophe matches, exact fallback and preserved filters.")
}

private suspend fun mixedRequests(browser: TestBrowser, source: HttpSource, manga: SManga, chapter: SChapter) =
    coroutineScope {
        val series = fixture("toongod", "series")
        val archive = fixture("toongod", "archive")
        val missing = "<html><body></body></html>"
        val pending = CompletableDeferred<Unit>()
        val reading = CompletableDeferred<Unit>()
        var maximum = 0
        browser.route = { url, tick ->
            maximum = maxOf(maximum, browser.active)
            when {
                url.encodedPath == chapter.url -> when (tick) {
                    0 -> missing
                    1 -> { reading.complete(Unit); null }
                    2 -> fixture("toongod", "reader")
                    else -> null
                }
                url.encodedPath == manga.url -> when (tick) {
                    0 -> series.replace("> 4 </div>", "> 5 </div>")
                    3 -> series
                    else -> null
                }
                url.queryParameter("s") == "Cancel" -> {
                    if (tick == 1) pending.complete(Unit)
                    if (tick == 0) missing else null
                }
                url.queryParameter("s") == "Winter Traveler" -> if (tick == 0) fixture("toongod", "search") else null
                url.queryParameter("s") == "Busy" -> when (tick) {
                    0 -> missing
                    2 -> "<html><head><title>429 Too Many Requests</title></head><body></body></html>"
                    else -> null
                }
                url.queryParameter("m_orderby") == "modified" -> if (tick == 0) archive else null
                else -> error("Unexpected navigation to $url")
            }
        }
        val before = WebView.visited.size
        val start = CoroutineStart.UNDISPATCHED
        val a = async(start = start) { source.getMangaUpdate(manga, emptyList(), true, true) }
        val b = async(start = start) { source.getSearchManga(1, "Cancel", FilterList()) }
        val c = async(start = start) { source.getPopularManga(2) }
        val d = async(start = start) { source.getLatestUpdates(1) }
        val e = async(start = start) { source.getPageList(chapter) }
        check(WebView.visited.size == before + 3)
        c.cancelAndJoin()
        pending.await()
        reading.await()
        b.cancelAndJoin()
        val recovered = source.getSearchManga(1, "Winter Traveler", FilterList())
        check(recovered.mangas.last().title == "Winter Star")
        check(d.await().mangas.last().title == "Second")
        check(a.await().chapters.map { it.chapter_number } == listOf(7f, 6.5f, 6f, 0f))
        check(e.await().map { it.index } == listOf(0, 1, 2))
        check(maximum == 3 && browser.active == 0)
        check(WebView.visited.size == before + 5 && WebView.destroyed == WebView.visited.size)
        rejects("refused") { source.getSearchManga(1, "Busy", FilterList()) }
        check(browser.active == 0 && WebView.destroyed == WebView.visited.size)
        println("Passed concurrent ToonGod lookup, reader, delayed chapter list, queue cancellation and recovery.")
    }
