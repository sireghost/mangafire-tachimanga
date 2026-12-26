package test.sites

import android.webkit.WebView
import androidx.preference.Preference
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.ZonedDateTime
import java.time.ZoneOffset
import kotlin.math.abs

private const val path = "/title/bb1-ocean"
private const val reader = "$path/1004-chapter-7"
private const val allRatings = "safe,suggestive,erotica,pornographic"
private const val marker = "comixweb.history"
private val domains = listOf("https://comix.li", "https://comix.st", "https://comix.ws")

private fun FilterList.tag(group: String, name: String, exclude: Boolean = false) {
    val items = filterIsInstance<Filter.Group<*>>().single { it.name == group }.state
    val item = items.filterIsInstance<Filter.TriState>().single { it.name == name }
    item.state = if (exclude) Filter.TriState.STATE_EXCLUDE else Filter.TriState.STATE_INCLUDE
}

internal suspend fun comix(source: HttpSource, prefs: Map<String, Preference>, factory: SourceFactory) {
    check(prefs.getValue("rating").currentValue == allRatings)
    check(prefs.getValue("merge").currentValue == false && prefs.getValue("fast").currentValue == true)
    check(prefs.getValue("domain").currentValue == domains.first())
    check(prefs.getValue("show_aliases").currentValue == false)
    TestBrowser().use { browser ->
        browser.html = fixture("comix", "archive")
        val popular = source.getPopularManga(1)
        check(browser.current.encodedPath == "/browse" && browser.current.queryParameter("sort") == "views_30d:desc")
        check(browser.current.queryParameter("content_rating") == allRatings)
        check(popular.hasNextPage && popular.mangas.map { it.title } == listOf("Grey Ocean", "Ocean"))
        check(popular.mangas.last().thumbnail_url == "https://comix.li/images/covers/bb/11/ocean.jpg")
        source.getLatestUpdates(1)
        check(browser.current.queryParameter("sort") == null && browser.current.queryParameter("content_rating") == allRatings)
        browser.raw = true
        val term = "[18+] Ocean (Official)"
        val search = source.getSearchManga(1, term, source.getFilterList())
        check(search.mangas.first().title == "Ocean" && search.mangas.first().url == path)
        check(browser.current.queryParameter("q") == "Ocean" && browser.current.queryParameter("sort") == "relevance:desc")
        val filters = source.getFilterList()
        val groups = filters.filterIsInstance<Filter.Group<*>>().associate { it.name to it.state.size }
        check(groups["Genres"] == 31 && groups["Formats"] == 9 && groups["Status"] == 5 && groups["Types"] == 4)
        check(groups["Tags"] == 26 && groups["Demographic"] == 4)
        val tags = source.getFilterList()
        tags.tag("Tags", "Regression")
        tags.tag("Tags", "Time Rewind")
        tags.tag("Tags", "Tragic Past", true)
        tags.select("Match genres, formats and tags", "Any selected")
        tags.choose("Types", "Manhwa")
        tags.select("Content rating", "Safe only")
        source.getSearchManga(1, "", tags)
        check(browser.current.queryParameter("genres_in") == "98878,98882")
        check(browser.current.queryParameter("genres_ex") == "98883")
        check(browser.current.queryParameter("genres_mode") == "or")
        check(browser.current.queryParameter("content_rating") == "safe")
        val creator = "https://comix.st/browse?authors=10%2C11&artists=12&unrelated=example&page=7#fragment"
        val collection = source.getSearchManga(1, creator, tags)
        check(collection.hasNextPage && collection.mangas.size == 2)
        check(browser.current.host == "comix.li" && browser.current.encodedPath == "/browse")
        check(browser.current.queryParameterNames == setOf("authors", "artists", "content_rating"))
        check(browser.current.queryParameter("authors") == "10,11" && browser.current.queryParameter("artists") == "12")
        check(browser.current.fragment == null && browser.current.queryParameter("content_rating") == allRatings)
        filters.select("Sort by", "Most followed")
        filters.select("Content rating", "All 18+")
        filters.choose("Types", "Manhwa", "Manhua")
        filters.choose("Demographic", "Josei", "Shounen")
        filters.choose("Status", "Releasing", "On hiatus")
        filters.tag("Genres", "Adventure")
        filters.tag("Genres", "Horror", true)
        filters.tag("Formats", "Full Color")
        filters.tag("Tags", "Webtoon/Webcomic")
        filters.select("Match genres, formats and tags", "Any selected")
        filters.textField("Min chapters", "7")
        filters.textField("Max chapters", "200")
        filters.textField("Year from", "2001")
        filters.textField("Year to", "2026")
        check(source.getSearchManga(1, term, filters).mangas.first().title == "Grey Ocean")
        val url = browser.current
        check(url.queryParameter("sort") == "follows_total:desc")
        check(url.queryParameter("content_rating") == "erotica,pornographic")
        check(url.queryParameter("types") == "manhwa,manhua" && url.queryParameter("demos") == "3,2")
        check(url.queryParameter("statuses") == "releasing,on_hiatus")
        check(url.queryParameter("genres_in") == "7,93172,98884" && url.queryParameter("genres_ex") == "15")
        check(url.queryParameter("genres_mode") == "or")
        check(url.queryParameter("min_chap") == "7" && url.queryParameter("max_chap") == "200")
        check(url.queryParameter("year_from") == "2001" && url.queryParameter("year_to") == "2026")
        browser.html = fixture("comix", "grid")
        val second = source.getSearchManga(2, term, filters)
        check(!second.hasNextPage && second.mangas.map { it.title } == listOf("Paper Boat", "Storm"))
        check(browser.current.queryParameter("page") == "2")
        val custom = "https://comix.ws/browse?content_rating=safe&genres_in=123456&sort=title%3Aasc&q=A+%26+B"
        check(!source.getSearchManga(2, custom, FilterList()).hasNextPage)
        check(browser.current.queryParameter("page") == "2" && browser.current.queryParameter("q") == "A & B")
        check(browser.current.queryParameter("genres_in") == "123456")
        check(browser.current.queryParameter("sort") == "title:asc" && browser.current.queryParameter("content_rating") == "safe")
        val count = WebView.visited.size
        filters.textField("Year to", "1999")
        rejects("range") { source.getSearchManga(1, term, filters) }
        filters.textField("Year to", "invalid")
        rejects("number") { source.getSearchManga(1, term, filters) }
        check(source.getSearchManga(1, "https://example.invalid$reader", FilterList()).mangas.isEmpty())
        rejects("filter") { source.getSearchManga(1, "https://comix.li/browse?authors=invalid", FilterList()) }
        for (invalid in listOf("https://example.invalid/browse?authors=12", "https://comix.li/browse?unknown=1",
            "https://comix.li:8080/browse?authors=12", "http://comix.li/browse?authors=12")) {
            check(source.getSearchManga(1, invalid, FilterList()).mangas.isEmpty())
        }
        check(count == WebView.visited.size)
        browser.html = "<html><body><main class='list-wrap'><p class='list-empty'>No comics match your filters.</p></main></body></html>"
        prefs.change("rating", "safe")
        val empty = source.getSearchManga(1, "No title + 한국어", FilterList())
        check(browser.current.queryParameter("content_rating") == "safe")
        check(browser.current.queryParameter("q") == "No title + 한국어")
        check(empty.mangas.isEmpty() && !empty.hasNextPage)
        prefs.change("rating", allRatings)
        println("Passed Comix filters, inclusion and exclusion, both catalog layouts, search ranking and Unicode.")

        browser.raw = false
        browser.html = fixture("comix", "series")
        val title = source.getSearchManga(1, "https://comix.ws$reader?test=1", FilterList()).mangas.single()
        check(title.url == path && title.initialized && title.status == SManga.ONGOING)
        check(title.title == "Ocean" && title.author == "Writer A, Writer B" && title.artist == "Artist C")
        check(title.genre == "Adventure, Fantasy, Full Color")
        check(title.description == "Two sailors find a hidden island.")
        check(browser.current.toString() == domains.first() + path)
        prefs.change("show_aliases", true)
        prefs.change("full_covers", false)
        val start = ZonedDateTime.now(ZoneOffset.UTC)
        val releases = source.getMangaUpdate(title, emptyList(), true, true)
        check(releases.manga.description!!.endsWith("Alternative titles\n바다\nThe Sea"))
        check(releases.manga.thumbnail_url!!.endsWith("/ocean@280.jpg"))
        val chapters = releases.chapters
        check(chapters.map { it.chapter_number } == listOf(7f, 7f, 6.5f, -1f))
        check(chapters.map { it.scanlator } == listOf("Harbor Scans", "Official · Example Press", null, null))
        check(chapters.map { it.name } == listOf("Ch.7 – Arrivals", "Ch.7", "Ch.6.5 – Side Story", "Vol.1"))
        val dates = listOf(start.minusDays(1), start.minusWeeks(2), start.minusMonths(11), start.minusYears(1))
        check(chapters.indices.all { abs(dates[it].toInstant().toEpochMilli() - chapters[it].date_upload) < 60_000 })
        val refreshed = source.getMangaUpdate(title, chapters, false, true).chapters
        check(refreshed.map { it.date_upload } == chapters.map { it.date_upload })
        browser.html = fixture("comix", "series").replace("1d ago", "2024-01-02")
        val corrected = source.getMangaUpdate(title, chapters, false, true).chapters
        check(corrected.first().date_upload == 1704153600000L)
        browser.html = fixture("comix", "series")
        prefs.change("merge", true)
        val merged = source.getMangaUpdate(title, chapters, false, true)
        check(merged.chapters.map { it.url } == listOf(chapters.first().url, chapters[2].url, chapters[3].url))
        prefs.change("prefer_official", true)
        val preferred = source.getMangaUpdate(title, merged.chapters, false, true)
        check(preferred.chapters.first().url == chapters[1].url && preferred.chapters.size == 3)
        val tagged = "<span class=\"mchap-row__vol\">Vol.1</span>"
        val labeled = fixture("comix", "series").replace("<span class=\"mchap-row__title\">Arrivals",
            tagged + "<span class=\"mchap-row__title\">Chapter 7 - Volume 1 (Arrival)")
        browser.html = labeled
        val oneVolume = source.getMangaUpdate(title, chapters, false, true)
        check(oneVolume.chapters.size == 3 && oneVolume.chapters.first().url == chapters[1].url)
        prefs.change("prefer_official", false)
        val firstChoice = source.getMangaUpdate(title, chapters, false, true)
        check(firstChoice.chapters.first().name == "Vol.1 – Ch.7 – (Arrival)")
        browser.html = labeled.replace(Regex(""">Ch\.7</span>\s*</a>"""), ">Ch.7</span>" +
            tagged.replace("Vol.1", "Vol.2") + "</a>")
        check(source.getMangaUpdate(title, chapters, false, true).chapters.size == 4)
        browser.html = fixture("comix", "series").replace("Arrivals", "Part 1")
        check(source.getMangaUpdate(title, chapters, false, true).chapters.size == 4)
        browser.html = fixture("comix", "series")
        prefs.change("merge", false)
        prefs.change("full_covers", true)
        prefs.change("show_aliases", false)
        check(source.getMangaUpdate(title, preferred.chapters, false, true).chapters.size == 4)
        println("Passed Comix official/group labels, volume names, synopsis, dates, opt-in merging and restoration.")

        browser.html = fixture("comix", "reader")
        for (domain in domains) {
            prefs.change("domain", domain)
            val fresh = factory.createSources().single() as HttpSource
            check(source.baseUrl == domain && fresh.baseUrl == domain && fresh.id == source.id)
            check(fresh.getMangaUrl(title) == domain + path && source.getChapterUrl(chapters.first()) == domain + reader)
            val pages = fresh.getPageList(chapters.first())
            check(browser.current.toString() == domain + reader)
            check(pages.map { it.index } == listOf(0, 1, 2))
            check(pages.map { it.imageUrl } == listOf("https://abc.example.site/hi/one",
                "https://def.example.site/hi/two", "https://abc.example.site/hi/three"))
            check(pages.all { fresh.image(it).header("Referer") == null })
        }
        prefs.change("domain", domains.first())
        for (replacement in listOf("127.0.0.1", "abcd.site", "cdn.example.invalid", "abc.example.site.invalid")) {
            browser.html = fixture("comix", "reader").replace("abc.example.site", replacement)
            rejects("page 1") { source.getPageList(chapters.first()) }
        }
        browser.html = fixture("comix", "reader").replace("/hi/one", "/other/one")
        rejects("page 1") { source.getPageList(chapters.first()) }
        rejects("invalid") { source.getPageList(SChapter.create().apply { this.url = "$path/not-a-chapter" }) }
        browser.html = "<html><body><div class='mpage__chapters'><div class='mchap-empty'>No chapters yet</div></div>" +
            "<h1 class='mpage__title'>Ocean</h1></body></html>"
        rejects("no releases") { source.getMangaUpdate(title, chapters, false, true) }
        check(source.getMangaUpdate(title, emptyList(), false, true).chapters.isEmpty())
        println("Passed Comix mirror switching with one library ID, native reader headers and empty-list safeguards.")
        withTimeout(15_000) { history(browser, source, prefs, title) }
    }
}

private fun page(total: Int, index: Int, template: String): String {
    val start = (index - 1) * 20
    val end = minOf(start + 20, total)
    val rows = (start until end).joinToString("") { i ->
        val num = total - i
        """<li class="mchap-item"><div class="mchap-row"><a class="mchap-row__primary" href="$path/${3000+num}-chapter-$num">
            <span class="mchap-row__ch">Ch.$num</span></a><span class="mchap-row__time">5d ago</span></div></li>"""
    }
    val nav = """<nav class="npager"><button class="npager__num is-active" aria-current="page">$index</button>""" +
        (if (end < total) """<button class="npager__num">${index + 1}</button>""" else "") + "</nav>"
    return template.substringBefore("<ul class=\"mchap-list\">") + """<ul class="mchap-list">$rows</ul>
        <div class="mchap-foot"><span class="mchap-foot__hint">Showing ${start+1} to $end of $total items</span></div>
        $nav</section></div></body></html>"""
}

private suspend fun history(browser: TestBrowser, source: HttpSource, prefs: Map<String, Preference>, title: SManga) {
    val template = fixture("comix", "series")
    var total = 45
    var once = 0
    var pages = 0
    browser.route = { _, tick ->
        if (tick == 0) { once = 0; pages = 0 }
        if (tick == 1) null else page(total, ++once, template).also { pages++ }
    }
    suspend fun update(saved: List<SChapter>) = source.getMangaUpdate(title, saved, false, true).chapters
    val old = update(emptyList())
    check(old.size == 45 && pages == 3 && old.first().chapter_number == 45f && old.last().chapter_number == 1f)
    val token = old.last().memo.getValue(marker) as JsonPrimitive
    val same = update(old)
    check(pages == 1 && same.size == 45 && same.last().memo[marker] == token)
    total = 46
    val advanced = update(old)
    check(advanced.size == 46 && pages == 2 && advanced.first().chapter_number == 46f)
    check(advanced.drop(1).map { it.url } == old.map { it.url })
    val changed = advanced.last().memo.getValue(marker) as JsonPrimitive
    check(changed != token && changed.content.substringBefore(':') == token.content.substringBefore(':'))
    check(old.last().memo[marker] == token)
    check(update(advanced).size == 46 && pages == 1)
    advanced.last().memo = JsonObject(mapOf(marker to JsonPrimitive("1:" + changed.content.substringAfter(':'))))
    check(update(advanced).size == 46 && pages == 3)
    prefs.change("fast", false)
    val full = update(old)
    check(full.size == 46 && pages == 3)
    check(update(full).size == 46 && pages == 3)
    prefs.change("fast", true)
    check(update(full).size == 46 && pages == 1)
    prefs.change("merge", true)
    check(update(old).size == 46 && pages == 3)
    prefs.change("merge", false)

    // A reordered release can be outside the 80 saved links available
    // to the WebView, even though the next full page still matches.
    total = 105
    val beforeMove = update(emptyList())
    var started = 0
    browser.route = { _, tick ->
        if (tick == 0) { once = 0; started++ }
        if (tick == 1) null else page(total, ++once, template)
            .replace("3105-chapter-105", "moved")
            .replace("3005-chapter-5", "3105-chapter-105")
            .replace("moved", "3005-chapter-5")
    }
    val moved = update(beforeMove)
    check(started == 2 && once == 6 && moved.size == beforeMove.size)
    check(moved.first().url == beforeMove[100].url && moved[100].url == beforeMove.first().url)
    check(moved.map { it.url }.toSet() == beforeMove.map { it.url }.toSet())
    check(update(moved).size == 105 && once == 1 && started == 3)
    println("Passed Comix incremental refresh, new and reordered releases, history expiry and full scans.")
}
