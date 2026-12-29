package test.sites

import android.webkit.WebView
import androidx.preference.Preference
import eu.kanade.tachiyomi.network.TransportFixture
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.time.Instant

internal suspend fun district(source: HttpSource, prefs: Map<String, Preference>, factory: SourceFactory) {
    DistrictChecks(source, prefs, factory).run()
}

private class DistrictChecks(
    private val source: HttpSource,
    private val prefs: Map<String, Preference>,
    private val factory: SourceFactory,
) {
    private val home = "https://mangadistrict.com"
    private val catalog = fixture("district", "catalog")
    private val series = fixture("district", "series")
    private val reader = fixture("district", "reader")
    private val path = "/series/river/"
    private val requests = mutableListOf<HttpUrl>()
    private var html = catalog
    private var redirect: String? = null
    private var status = 200
    private var retryAfter: String? = null
    private var matureStatus = 200
    private var stalePage = false
    private val before = WebView.visited.size
    private val strictMerge = source.name == "MangaDistrict Merge"

    suspend fun run() {
        if (strictMerge) {
            check(prefs.getValue("merge_titles").currentValue == true)
            // Keep the baseline search assertions focused on the unchanged source
            // behavior. The dedicated merge checks run after the baseline suite.
            prefs.change("merge_titles", false)
        }
        TransportFixture.reply = { incoming ->
            check(incoming.method == "GET" && incoming.header("Referer") == "$home/")
            check(incoming.url.host == "mangadistrict.com")
            requests.add(incoming.url)
            val final = redirect?.let { incoming.newBuilder().url(it).build() } ?: incoming
            val original = when {
                incoming.url.queryParameter("adult") == "1" && incoming.url.queryParameter("s") == "The River" -> catalog
                else -> html
            }
            val body = if (incoming.url.encodedPath.endsWith("/page/2/") && !stalePage) {
                original.replace("class=\"current\">1", "class=\"current\">2")
            } else original
            val code = if (incoming.url.queryParameter("adult") == "1") matureStatus else status
            Response.Builder().request(final).protocol(Protocol.HTTP_1_1).code(code).message("Test")
                .apply { retryAfter?.let { header("Retry-After", it) } }
                .body(body.toResponseBody()).build()
        }
        covers()
        checkMadaraLinks(source, prefs, home, "series", { requests.size }, { requests.last() })
        migration()
        val releases = metadata()
        readerPages(releases)
        errors()
        browserEditions()
    }

    private suspend fun covers() {
        check(prefs.getValue("web_view").currentValue == false && prefs.getValue("full_covers").currentValue == true)
        check(prefs.getValue("rank").currentValue == true && prefs.getValue("rating").currentValue == "all")
        val latest = source.getLatestUpdates(1)
        check(latest.hasNextPage && latest.mangas.size == 2)
        check(requests.single().toString() == "$home/series/?m_orderby=modified")
        check(latest.mangas.last().thumbnail_url == "https://cdn.mangadistrict.com/thumbnail/river.webp")
        html = catalog.replace(
            "data-default-src=\"https://cdn.mangadistrict.com/thumbnail/river.webp\"",
            "data-mature-static=\"https://cdn.mangadistrict.com/thumbnail/river-full.webp\" " +
                "data-default-src=\"https://cdn.mangadistrict.com/thumbnail/river.webp\"",
        )
        val matureCover = source.getPopularManga(1)
        check(matureCover.mangas.single { it.url == path }.thumbnail_url ==
            "https://cdn.mangadistrict.com/thumbnail/river-full.webp")
        html = catalog.replace(
            "</body>",
            "<div class='page-item-detail'><div class='item-thumb'><a href='/series/river/'>" +
                "<img data-mature-static='https://cdn.mangadistrict.com/thumbnail/river-full.webp'></a></div>" +
                "<div class='post-title'><a href='/series/river/'>The River</a></div></div></body>",
        )
        val duplicateCover = source.getPopularManga(1)
        check(duplicateCover.mangas.single { it.url == path }.thumbnail_url ==
            "https://cdn.mangadistrict.com/thumbnail/river-full.webp")
        prefs.change("full_covers", false)
        check(source.getPopularManga(1).mangas.single { it.url == path }.thumbnail_url ==
            "https://cdn.mangadistrict.com/thumbnail/river.webp")
        prefs.change("full_covers", true)
        html = catalog.replace(
            "data-default-src=\"https://cdn.mangadistrict.com/thumbnail/river.webp\"",
            "data-srcset=\"https://cdn.mangadistrict.com/thumbnail/river-350.webp 350w, " +
                "https://cdn.mangadistrict.com/thumbnail/river-700.webp 700w\" " +
                "data-default-src=\"https://cdn.mangadistrict.com/thumbnail/river-350.webp\"",
        )
        val srcsetCover = source.getPopularManga(1)
        check(srcsetCover.mangas.single { it.url == path }.thumbnail_url ==
            "https://cdn.mangadistrict.com/thumbnail/river-700.webp")
        html = html.replace("data-srcset=", "data-mature-static='/thumbnail/river-full.webp' data-srcset=")
        check(source.getPopularManga(1).mangas.single { it.url == path }.thumbnail_url ==
            "$home/thumbnail/river-full.webp")
        html = html.replace("/thumbnail/river-full.webp", "https://unrelated.invalid/wrong.webp")
        check(source.getPopularManga(1).mangas.single { it.url == path }.thumbnail_url ==
            "https://cdn.mangadistrict.com/thumbnail/river-700.webp")
        val picture = "<picture><source media='print' srcset='/print.webp 5x'>" +
            "<source type='image/webp' srcset='/river-small.webp 1x, /river-large.webp 3x, https://bad.invalid/art.jpg 4x'>" +
            "<img src='/river-small.webp'></picture>"
        html = catalog.replace(Regex("""<img[^>]*data-default-src="[^"]*river.webp"[^>]*>"""), picture)
        check(source.getPopularManga(1).mangas.single { it.url == path }.thumbnail_url == "$home/river-large.webp")
        prefs.change("full_covers", false)
        check(source.getPopularManga(1).mangas.single { it.url == path }.thumbnail_url == "$home/river-small.webp")
        prefs.change("full_covers", true)
        html = catalog
        source.getPopularManga(2)
        check(requests.last().toString() == "$home/series/page/2/?m_orderby=views")
        stalePage = true
        rejects("page 2") { source.getPopularManga(2) }
        stalePage = false
    }

    private suspend fun migration() {
        val found = source.getSearchManga(1, "[18+]  The\u200bRiver  (Official)", FilterList())
        check(found.mangas.first().title == "The River" && found.mangas.first().url == path)
        check(requests.last().queryParameter("s") == "The River" && requests.last().queryParameter("adult") == null)
        val advanced = source.getFilterList()
        val genres = advanced.filterIsInstance<Filter.Group<*>>().single { it.name == "Genres" }.state
        check(genres.size == 104)
        advanced.choose("Genres", "Manhwa", "Action", "Sci-Fi")
        advanced.select("Match genres", "All selected")
        advanced.choose("Status", "Completed", "On hold")
        advanced.select("Content rating", "Only 18+")
        advanced.select("Sort by", "Highest rated")
        advanced.textField("Author", "Long & Short")
        advanced.textField("Artist", "例 + B")
        advanced.textField("Release year", "2008")
        source.getSearchManga(2, "50% #1?", advanced)
        val url = requests.last()
        check(url.encodedPath == "/page/2/" && url.queryParameter("s") == "50% #1?")
        check(url.queryParameter("adult") == "1" && url.queryParameter("op") == "1")
        check(url.queryParameterValues("genre[]") == listOf("action","manhwa","sci-fi"))
        check(url.queryParameterValues("status[]") == listOf("end","on-hold"))
        check(url.queryParameter("artist") == "例 + B" && url.queryParameter("author") == "Long & Short")
        check(url.queryParameter("release") == "2008" && url.queryParameter("m_orderby") == "rating")
        advanced.textField("Release year", "abc")
        rejects("Release year") { source.getSearchManga(1, "", advanced) }
        prefs.change("rating", "0")
        val fresh = factory.createSources().single() as HttpSource
        fresh.getLatestUpdates(1)
        fresh.getPopularManga(1)
        fresh.getSearchManga(1,"The River", FilterList())
        check(requests.takeLast(3).all { it.queryParameter("adult") == "0" && it.queryParameter("post_type") == "wp-manga" })
        val once = fresh.getFilterList()
        once.select("Content rating", "All ratings")
        fresh.getSearchManga(1, "The River", once)
        check(requests.last().queryParameter("adult") == null && prefs.getValue("rating").currentValue == "0")
        prefs.change("rating", "all")
        prefs.change("rank", false)
        check(source.getSearchManga(1, "The River (Official)", FilterList()).mangas.first().title == "Other")
        check(requests.last().queryParameter("s") == "The River (Official)")
        prefs.change("rank", true)
        html = catalog.replace(">Other<", ">The River (Uncensored Fan Edition)<")
            .replace(">The River<", ">The River (Official Uncensored)<")
        val first = source.getSearchManga(1, "[18+]The River", FilterList())
        check(first.mangas.size == 2 && first.mangas.first().title.endsWith("(Uncensored Fan Edition)"))
        prefs.change("edition", "official")
        val second = source.getSearchManga(1, "The River", FilterList())
        check(second.mangas.size == 2 && second.mangas.first().title.endsWith("(Official Uncensored)"))
        val selected = source.getSearchManga(1, "The River(Uncensored Fan Edition)[18+]", FilterList())
        check(selected.mangas.first().title.endsWith("(Uncensored Fan Edition)"))
        check(requests.last().queryParameter("s") == "The River")
        for ((key, title) in listOf("official+uncensored" to "Official Uncensored",
            "fan+uncensored" to "Uncensored Fan Edition")) {
            prefs.change("edition", key)
            val chosen = source.getSearchManga(1, "The River", FilterList())
            check(chosen.mangas.first().title.endsWith("($title)"))
            check(chosen.mangas.size == 2)
        }
        prefs.change("edition", "official")
        for (term in listOf("[R-18]The River(Official)", "The River (Lezhin Official)", "The River (Official Uncensored)")) {
            source.getSearchManga(1, term, FilterList())
            check(requests.last().queryParameter("s") == "The River")
        }
        for (literal in listOf("The River (Season 2)", "The River (The Official Guide)", "The (Fan) River",
            "The River (Official 다른)", "The River (A Mature Story)")) {
            source.getSearchManga(1, literal, FilterList())
            check(requests.last().queryParameter("s") == literal)
        }
        prefs.change("edition", "")
        html = "<main>No matches found. Try a different search.</main>"
        val empty = source.getSearchManga(1, "Unknown", FilterList())
        check(empty.mangas.isEmpty() && !empty.hasNextPage)
        val fallbackStart = requests.size
        val adultFallback = source.getSearchManga(1, "The River", FilterList())
        check(adultFallback.mangas.first().title == "The River")
        check(requests.drop(fallbackStart).map { it.queryParameter("adult") } == listOf(null, "1"))
        check(adultFallback.hasNextPage)
        val next = source.getSearchManga(2, "The River", FilterList())
        check(next.mangas.isNotEmpty() && !next.hasNextPage && requests.size == fallbackStart + 3)
        check(requests.last().encodedPath == "/page/2/" && requests.last().queryParameter("adult") == "1")
        val changed = source.getFilterList()
        changed.choose("Genres", "Manhwa")
        check(source.getSearchManga(2, "The River", changed).mangas.isEmpty())
        check(requests.last().queryParameter("adult") == null)
        check(source.getSearchManga(2, "Another title", FilterList()).mangas.isEmpty())
        check(requests.last().queryParameter("adult") == null)
        val safeOnly = source.getFilterList()
        safeOnly.select("Content rating", "Exclude 18+")
        check(source.getSearchManga(2, "The River", safeOnly).mangas.isEmpty())
        check(requests.last().queryParameter("adult") == "0")
        html = catalog.replace(">The River<", ">Unrelated Title<")
        val exactAdultStart = requests.size
        val exactAdult = source.getSearchManga(1, "The River", FilterList())
        check(exactAdult.mangas.any { it.title == "The River" })
        check(requests.drop(exactAdultStart).map { it.queryParameter("adult") } == listOf(null, "1"))
        source.getSearchManga(2, "The River", FilterList())
        check(requests.last().queryParameter("adult") == null)
        val migration = source.getFilterList()
        migration.choose("Genres", "Manhwa")
        migration.textField("Author", "Long & Short")
        val populatedStart = requests.size
        val populated = source.getSearchManga(1, "The River (Official)", migration)
        check(requests.drop(populatedStart).map { it.queryParameter("adult") } == listOf(null, "1")) {
            "A populated All ratings filter must allow exactly one explicit adult=1 retry"
        }
        check(requests.drop(populatedStart).all { it.queryParameter("genre[]") == "manhwa" &&
            it.queryParameter("author") == "Long & Short" && it.queryParameter("s") == "The River" })
        check(populated.mangas.map { it.title } == listOf("The River", "Other"))
        check(migration.filterIsInstance<Filter.Select<*>>().single { it.name == "Content rating" }.state == 0)
        matureStatus = 503
        val partial = source.getSearchManga(1, "The River", migration)
        check(partial.mangas.map { it.title } == listOf("Other", "Unrelated Title") && partial.hasNextPage)
        html = "<main>No matches found.</main>"
        rejects("HTTP 503") { source.getSearchManga(1, "The River", migration) }
        matureStatus = 200
        val limitedStart = requests.size
        source.getSearchManga(2, "The River", migration)
        migration.select("Sort by", "Trending")
        source.getSearchManga(1, "The River", migration)
        migration.select("Sort by", "Default")
        migration.select("Content rating", "Exclude 18+")
        check(source.getSearchManga(1, "The River", migration).mangas.isEmpty())
        migration.select("Content rating", "Only 18+")
        source.getSearchManga(1, "Another title", migration)
        prefs.change("rank", false)
        source.getSearchManga(1, "The River", source.getFilterList())
        prefs.change("rank", true)
        check(requests.drop(limitedStart).map { it.queryParameter("adult") } == listOf(null, null, "0", "1", null))
        html = catalog
        districtEditions(source, prefs, strictMerge)
        html = "<main>Unexpected layout</main>"
        rejects("catalog") { source.getLatestUpdates(1) }
        println("Passed MangaDistrict settings, filter combinations, edition tags, covers, duplicate cards and empty results.")
    }

    private suspend fun metadata(): List<SChapter> {
        html = series
        val direct = source.getSearchManga(1, "$home${path}chapter-0/?from=search", FilterList()).mangas.single()
        check(direct.url == path && direct.initialized && direct.status == SManga.COMPLETED)
        check(direct.author == "Writer A" && direct.artist == "Painter B, Artist C" && direct.genre == "Adventure, Manhwa")
        check(direct.description == "First line.\n\nSecond paragraph.")
        check(source.getMangaUrl(direct) == "$home$path")
        val names = "The River · River, Run · RIVER, RUN · 강 · N/A"
        html = series.replace("</h1>", "</h1><div class='mtp-alt'><p class='mtp-clamp-body'>$names</p></div>")
        check(prefs.getValue("show_aliases").currentValue == false)
        check(source.getMangaUpdate(direct, emptyList(), true, false).manga.description == direct.description)
        prefs.change("show_aliases", true)
        val expected = direct.description + "\n\nAlternative titles\nRiver, Run\n강"
        check(source.getSearchManga(1, home + path, FilterList()).mangas.single().description == expected)
        check(source.getMangaUpdate(direct, emptyList(), true, true).manga.description == expected)
        prefs.change("show_aliases", false)
        html = series
        val detailCover = series.replace(
            "</body>",
            "<div class='mtp-cover'><img data-mature-static='https://cdn.mangadistrict.com/thumbnail/river-full.webp' " +
                "data-default-src='https://cdn.mangadistrict.com/thumbnail/river.webp'></div></body>",
        )
        html = detailCover
        val fullCover = source.getSearchManga(1, "$home$path", FilterList()).mangas.single()
        check(fullCover.thumbnail_url == "https://cdn.mangadistrict.com/thumbnail/river-full.webp")
        html = series
        check(source.getMangaUpdate(fullCover, emptyList(), true, false).manga.thumbnail_url == fullCover.thumbnail_url)
        val rotating = source.getMangaUpdate(fullCover, emptyList(), true, false).manga
        rotating.thumbnail_url = fullCover.thumbnail_url + "?revision=1"
        html = series.replace("river.webp", "river.webp?revision=2")
        val fresh = source.getMangaUpdate(rotating, emptyList(), true, false).manga
        check(fresh.thumbnail_url == "https://cdn.mangadistrict.com/thumbnail/river.webp?revision=2")
        html = series.replace("river.webp", "loading.avif")
        check(source.getMangaUpdate(fresh, emptyList(), true, false).manga.thumbnail_url == fresh.thumbnail_url)
        html = series.replace("/thumbnail/river.webp", "/thumbnail/new-artwork.webp")
        check(source.getMangaUpdate(fullCover, emptyList(), true, false).manga.thumbnail_url ==
            "https://cdn.mangadistrict.com/thumbnail/new-artwork.webp")
        html = detailCover
        prefs.change("full_covers", false)
        val smallCover = source.getSearchManga(1, "$home$path", FilterList()).mangas.single()
        check(smallCover.thumbnail_url == "https://cdn.mangadistrict.com/thumbnail/river.webp")
        check(source.getMangaUpdate(fullCover, emptyList(), true, false).manga.thumbnail_url == smallCover.thumbnail_url)
        prefs.change("full_covers", true)
        html = series
        val prior = requests.size
        for (foreign in listOf("https://mangadistrict.com.invalid/series/river/?a=secret",
                                "http://mangadistrict.com/series/river/", "https://mangadistrict.com@evil.example/series/river/")) {
            check(source.getSearchManga(1, foreign, FilterList()).mangas.isEmpty())
        }
        check(source.getSearchManga(2, "$home$path", FilterList()).mangas.isEmpty())
        source.getMangaUpdate(direct, emptyList(), false, false)
        check(requests.size == prior)
        val update = source.getMangaUpdate(direct, emptyList(), true, true)
        check(requests.size == prior + 1)
        val chapters = update.chapters
        for (count in listOf("4 of 6", "4 / 6 chapters", "Showing 1–4 of 6 releases", "Chapters (6)",
            "Total chapters: 6", "Releases: 1–4 of 6", "Chapters：6", "Total: 6 releases")) {
            html = series.replace("class=\"mtp-count\">4", "class=\"mtp-count\">$count")
            rejects("incomplete") { source.getMangaUpdate(direct, chapters, false, true) }
        }
        html = series.replace("class=\"mtp-count\">4", "class=\"mtp-count\">Showing 1–4 of 4 chapters")
        check(source.getMangaUpdate(direct, chapters, false, true).chapters.size == 4)
        html = series.replace("<body>", "<body><header><h1>Browse</h1></header>")
            .replace("</body>", "<aside><div class='mtp-credit'><dt>Author(s)</dt><dd>Another writer</dd></div></aside></body>")
            .replace("class=\"mtp mtp-type-manga", "class=\"page-content-listing mtp mtp-type-manga")
            .replace("data-cur=\"desc\"", "data-cur=\"asc\"")
        val wrapped = source.getMangaUpdate(direct, chapters, true, true)
        check(wrapped.manga.title == direct.title && wrapped.manga.author == direct.author)
        check(wrapped.chapters.map { it.url } == chapters.map { it.url }.reversed())
        html = series
        check(chapters.map { it.chapter_number } == listOf(9.5f, 9f, 9f, 0f))
        check(chapters.map { it.url }.distinct().size == 4 && chapters[2].scanlator == "Example Scans")
        check(chapters.first().date_upload == Instant.parse("2024-02-29T00:00:00Z").toEpochMilli())
        check(chapters.first().scanlator == null && source.getChapterUrl(chapters.first()) == "$home${path}chapter-9-5/")
        // MangaDistrict sometimes puts a volume slug between the series and
        // chapter slugs. Keep those releases instead of rejecting the whole list
        // as incomplete.
        html = series.replace("/series/river/chapter-9-alt/", "/series/river/v1/chapter-9-alt/")
        val nested = source.getMangaUpdate(direct, emptyList(), false, true).chapters
        check(nested.any { it.url == "/series/river/v1/chapter-9-alt/" })
        for (href in listOf("$home/series/river/v1/chapter-9-alt/", "$home/series/river/v1/chapter-9-alt?order=old",
            "https://www.mangadistrict.com/series/river/v1/chapter-9-alt/")) {
            html = series.replace("/series/river/chapter-9-alt/", href)
            val links = source.getMangaUpdate(direct, chapters, false, true).chapters
            check(links.map { it.url } == nested.map { it.url })
        }
        for (href in listOf("$home/series/river/v1//chapter-9-alt/", "$home/series/river-other/v1/chapter-9-alt/",
            "$home/series/river/v1/%2fchapter-9-alt/", "https://example.invalid/series/river/v1/chapter-9-alt/",
            "/series/river/v1/../chapter-9-alt/", "$home/series/river/v1/%2E%2e/chapter-9-alt/?read=1")) {
            html = series.replace("/series/river/chapter-9-alt/", href)
            rejects("incomplete") { source.getMangaUpdate(direct, chapters, false, true) }
        }
        html = series
        check(source.getMangaUpdate(direct, chapters, true, false).chapters === chapters)
        html = series.replace("2024-02-29", "2023-02-29").replace("2024-01-31", "2024-01-31T12:15:00Z")
        val differentDates = source.getMangaUpdate(direct, chapters, false, true).chapters
        check(differentDates.first().date_upload == 0L)
        check(differentDates[1].date_upload == Instant.parse("2024-02-01T00:00:00Z").toEpochMilli())
        check(differentDates[2].date_upload == Instant.parse("2024-01-31T00:00:00Z").toEpochMilli())
        for ((title, label) in listOf("The River (Official)" to "Official edition",
             "The River (Uncensored Fan Edition)" to "Fan edition", "The River (Unofficial)" to "Unofficial edition",
             "The River (Uncensored)" to null, "The Official River" to null, "The River (The Official Guide)" to null,
             "The River (A Fan)" to null, "The (Official) River" to null)) {
            html = series.replace("The River", title)
            val refreshed = source.getMangaUpdate(direct, chapters, false, true)
            check(refreshed.chapters.first().scanlator == label && refreshed.chapters[2].scanlator == "Example Scans")
        }
        prefs.change("show_edition", false)
        html = series.replace("The River", "The River (Official)")
        check(source.getMangaUpdate(direct, chapters, false, true).chapters.first().scanlator == null)
        prefs.change("show_edition", true)
        html = series.replace("data-cur=\"desc\"", "data-cur=\"asc\"")
        check(source.getMangaUpdate(direct, chapters, false, true).chapters.first().chapter_number == 0f)
        val uncounted = series.replace("<span class=\"mtp-count\">4</span>", "")
        html = uncounted
        check(source.getMangaUpdate(direct, chapters, false, true).chapters.size == 4)
        html = uncounted.replace("/series/river/chapter-9-alt/", "/series/other/chapter-9-alt/")
        rejects("incomplete") { source.getMangaUpdate(direct, emptyList(), false, true) }
        html = uncounted.replace("/series/river/chapter-9-alt/", "/series/river/chapter-9/")
        rejects("incomplete") { source.getMangaUpdate(direct, chapters, false, true) }
        html = series.replace("data-cur=\"desc\"", "aria-busy=\"true\"")
        rejects("incomplete") { source.getMangaUpdate(direct, chapters, false, true) }
        html = series.replace("/series/river/chapter-9-alt/","/series/missing/chapter-9-alt/")
        rejects("incomplete") { source.getMangaUpdate(direct, chapters, true, true) }
        html = "<html><title>Just a moment...</title></html>"
        rejects("verification") { source.getMangaUpdate(direct, chapters, true, true) }
        html = series
        redirect = "$home/series/wrong-title/"
        rejects("redirected") { source.getMangaUpdate(direct, chapters, true, true) }
        redirect = "https://invalid.example/series/river/"
        rejects("redirected") { source.getMangaUpdate(direct, chapters, true, true) }
        redirect = null
        println("Passed MangaDistrict metadata, single-request updates, dates, distinct translations and partial-list rejection.")
        return chapters
    }

    private suspend fun readerPages(chapters: List<SChapter>) {
        html = reader
        val pages = source.getPageList(chapters.first())
        check(requests.last().queryParameter("style") == "list")
        check(pages.map { it.index } == listOf(0, 1, 2))
        check(pages[1].imageUrl == "https://cdn.mangadistrict.com/images/second.webp?a=1&b=2")
        check(pages.all { source.image(it).header("Referer") == "$home/" })
        for (key in listOf("data-lazy-srcset", "data-original-srcset")) {
            html = reader.replaceFirst("class=\"page-break\"", "class=\"new-slot\"").replace(
                Regex("""<img id="image-0"[^>]+>"""),
                "<img id='image-0' $key='/small.webp 120w, /big.webp 950w, https://bad.invalid/other.webp 1050w'>" +
                    "<img id='image-promo' src='/promo.png'><img src='/banner.jpg'>",
            )
            val recovered = source.getPageList(chapters.first())
            check(recovered.size == pages.size && recovered.first().imageUrl == "$home/big.webp")
            html = html.replace("id='image-0'", "id='image-4'")
            rejects("incomplete") { source.getPageList(chapters.first()) }
        }
        html = reader.replace("data-lazy-src=\"https://cdn.mangadistrict.com/images/third.png\"",
            "data-srcset='/page-small.webp 1x, /page.webp?crop=0,30 2x'")
        check(source.getPageList(chapters.first())[2].imageUrl == "$home/page.webp?crop=0,30")
        val full = "/page.webp?crop=0,30"
        val sized = html
        for (choices in listOf(full, "/small.webp .75x, $full", "$full, /smaller.webp .5x",
            "data:image/gif;base64,blank, $full, https://bad.invalid/ad.webp 4x",
            "/bad.webp 4x 8x, /empty.webp 0w, $full, /overflow.webp 1e500x")) {
            html = sized.replace("/page-small.webp 1x, $full 2x", choices)
            check(source.getPageList(chapters.first())[2].imageUrl == home + full) { choices }
        }
        html = sized
        html = html.replace("/page-small.webp 1x, /page.webp?crop=0,30 2x", "/placeholder.jpg 1x, data:image/png;base64,blank 2x")
        rejects("page 3") { source.getPageList(chapters.first()) }
        html = reader.replace(Regex("""<img id="image-0"[^>]+>"""),
            "<picture><source srcset='/small.webp 120w, /big.webp?crop=0,30 950w'>" +
                "<img id='image-0' src='/small.webp'></picture>")
        check(source.getPageList(chapters.first()).first().imageUrl == "$home/big.webp?crop=0,30")
        html = html.replace("id='image-0'", "id='image-0' data-src='/original.webp'")
        check(source.getPageList(chapters.first()).first().imageUrl == "$home/original.webp")
        html = reader.replace("image-1\"", "image-3\"")
        rejects("incomplete") { source.getPageList(chapters.first()) }
        html = reader.replace(Regex("""<div class="page-break">\s*<img id="image-0"[^>]+>\s*</div>"""), "")
        rejects("incomplete") { source.getPageList(chapters.first()) }
        val trailing = "<div class='page-break'><span class='loader'></span></div>"
        html = reader.replace("<div hidden", "$trailing<div hidden")
        rejects("page 4") { source.getPageList(chapters.first()) }
        val fallback = "<noscript><img id='image-3' src='/fallback.webp'></noscript>"
        html = reader.replace("<div hidden", "<div class='page-break'>$fallback</div><div hidden")
        rejects("page 4") { source.getPageList(chapters.first()) }
        html = html.replace(fallback, fallback + "<picture><img id='image-3' data-src='/final.webp'></picture>")
        check(source.getPageList(chapters.first()).map { it.imageUrl } == pages.map { it.imageUrl } + "$home/final.webp")
        for (element in listOf("class=\"page-break\"", "id=\"image-0\"")) {
            html = reader.replaceFirst(element, "$element aria-busy='true'")
            rejects("page 1") { source.getPageList(chapters.first()) }
        }
        html = reader.replace("<div hidden", "<div class='page-break ad'></div><div hidden")
        check(source.getPageList(chapters.first()).map { it.imageUrl } == pages.map { it.imageUrl })
        html = reader.replace("</body>", "<select id='single-pager'>" + "<option></option>".repeat(9) + "</select></body>")
        rejects("List style") { source.getPageList(chapters.first()) }
        val hidden = "<section hidden><div class='reading-content'></div>" +
            "<select id='single-pager'>" + "<option></option>".repeat(9) + "</select></section>"
        html = reader.replace("<body>", "<body>$hidden")
        check(source.getPageList(chapters.first()).map { it.imageUrl } == pages.map { it.imageUrl })
        html = reader.replace("https://cdn.mangadistrict.com/images/first.jpg", "https://invalid.example/bad")
        rejects("page 1") { source.getPageList(chapters.first()) }
        html = "<form class='post-password-form'></form>"
        rejects("requires access") { source.getPageList(chapters.first()) }
        for (bad in listOf("/series/river/../", "/series/river/%2e%2e/", "/series/river/x%2Fy/", "/series/page/2/",
            "/series/river//extra/", "/series/river/extra//", "/series/river/extra/./", "/series//chapter-9/")) {
            rejects("Invalid") { source.getPageList(SChapter.create().apply { this.url = bad }) }
        }
    }

    private suspend fun errors() {
        check(WebView.visited.size == before)
        html = "<main>No matches found</main>"
        for (code in listOf(401, 403, 404, 410, 429, 500, 503)) {
            status = code
            rejects("HTTP $code") { source.getSearchManga(1, "The River", FilterList()) }
        }
        status = 429
        retryAfter = "1"
        // The older request is still in flight when the second one receives
        // a 429. Return its expired 503 limit last without relying on a race.
        val startedAt = requests.size
        val original = TransportFixture.reply
        TransportFixture.reply = { incoming ->
            val response = original(incoming)
            if (incoming.url.queryParameter("m_orderby") == "views") {
                runBlocking { withTimeout(3_000) { rejects("wait") { source.getLatestUpdates(1) } } }
                response.newBuilder().code(503).header("Retry-After", "Thu, 01 Jan 1970 00:00:00 GMT").build()
            } else response
        }
        try {
            rejects("wait") { source.getPopularManga(1) }
        } finally {
            TransportFixture.reply = original
        }
        val refusedAt = requests.size
        check(refusedAt == startedAt + 2)
        rejects("wait") { source.getPopularManga(1) }
        check(requests.size == refusedAt)
        kotlinx.coroutines.delay(1050)
        status = 200
        retryAfter = null
        html = catalog
        check(source.getPopularManga(1).mangas.size == 2 && requests.size == refusedAt + 1)
        println("Passed MangaDistrict HTTP errors and Retry-After handling for queued migrations.")
        println("Passed MangaDistrict page order, request headers, unsafe links and access notices.")
    }

    // Follow the same catalog through both signed extensions with direct HTTP disabled.
    // A label is useful only if choosing it opens that edition's own reader.
    private suspend fun browserEditions() = TestBrowser().use { browser ->
        TransportFixture.reply = { error("Unexpected network access after enabling WebView") }
        prefs.change("web_view", true)
        browser.html = catalog
        check(source.getPopularManga(1).mangas.map { it.url } == listOf("/series/other/", path))
        check(browser.current.toString() == "$home/series/?m_orderby=views")
        val editions = linkedMapOf(
            path to ("The River" to "Unlabeled"),
            "/series/river-fan/" to ("The River (Fan Edition)" to "Fan"),
            "/series/river-official/" to ("The River (Official)" to "Official"),
            "/series/river-extra/" to ("The River (Official Uncensored)" to "Official · Uncensored"),
        )
        val cards = editions.entries.joinToString("", "<html><body>", "</body></html>") { (url, entry) ->
            "<div class='page-item-detail'><div class='post-title'><a href='$url'>${entry.first}</a></div></div>"
        }
        val chapter = "chapter-9-5/"
        var changedAuthor = false
        var artwork = "river.webp"
        var slowList = false
        val rendered = mutableSetOf<String>()
        browser.route = { url, tick ->
            val address = url.encodedPath
            when {
                tick == 0 && address == "/" -> cards
                tick == 0 && address.endsWith(chapter) -> {
                    check(url.queryParameter("style") == "list")
                    reader.replace("/images/", "/images/${address.substringAfter("/series/")}")
                }
                address in editions && (tick == 0 || (slowList && tick == 3)) -> {
                    if (tick == 3) rendered.add(address)
                    val credit = if (changedAuthor && address == path) "Writer B" else "Writer A"
                    val page = series.replace(path, address).replace("The River", editions.getValue(address).first)
                        .replace("Writer A", credit).replace("river.webp", artwork)
                    if (slowList && tick == 0 && (!strictMerge || address == path))
                        page.replace("data-cur=", "aria-busy='true' data-cur=")
                        .replace("Example Scans", "Loading") else page
                }
                else -> null
            }
        }
        if (strictMerge) prefs.change("merge_titles", true)
        try {
            suspend fun search() = source.getSearchManga(1, "The River (Official Uncensored)", source.getFilterList()).mangas
            val before = WebView.visited.size
            val results = search()
            val title = results.first()
            if (strictMerge) {
                check(results.size == 1 && title.title == "The River" && title.url.startsWith("merged:"))
                val complete = source.getMangaUpdate(title, emptyList(), true, true)
                check(WebView.visited.size == before + 1 + editions.size) { "WebView loaded the same editions twice" }
                check(complete.chapters.size == 16 && complete.manga.description == title.description)
                val second = source.getMangaUpdate(title, emptyList(), false, true)
                check(WebView.visited.size == before + 1 + 2 * editions.size)
                check(second.chapters.map { it.url } == complete.chapters.map { it.url })
                check(search().single().url == title.url)
                val fresh = WebView.visited.size
                val refreshed = source.getMangaUpdate(title, complete.chapters, false, true)
                check(WebView.visited.size == fresh + editions.size)
                check(refreshed.chapters.map { it.url } == complete.chapters.map { it.url })
            } else {
                check(results.map { it.url }.toSet() == editions.keys && title.url == "/series/river-extra/")
            }
            browser.raw = true
            slowList = true
            if (strictMerge) {
                check(search().single().url == title.url)
                check(rendered.isEmpty()) { "Search waited for a delayed chapter list" }
            }
            val loading = WebView.visited.size
            val list = source.getMangaUpdate(title, emptyList(), true, true).chapters
            val expected = if (strictMerge) editions else editions.filterKeys { it == title.url }
            check(WebView.visited.size == loading + expected.size) { "A partial preview skipped an edition" }
            check(rendered == setOf(if (strictMerge) path else title.url))
            check(list.none { it.scanlator?.contains("Loading") == true })
            check(list.size == expected.size * 4 && list.distinctBy { it.url }.size == list.size)
            for ((url, entry) in expected) {
                val release = list.single { it.url == url + chapter }
                if (strictMerge) {
                    check(release.scanlator == entry.second)
                    check(list.single { it.url == url + "chapter-9-alt/" }.scanlator == "${entry.second} · Example Scans")
                }
                val pages = source.getPageList(release)
                check(pages.size == 3 && pages.first().imageUrl ==
                    "https://cdn.mangadistrict.com/images/${release.url.substringAfter("/series/")}first.jpg")
            }
            slowList = false
            artwork = "replacement.webp?revision=2"
            val saved = source.getMangaUpdate(title, list, true, false).manga
            check(saved.thumbnail_url == "https://cdn.mangadistrict.com/thumbnail/$artwork")
            artwork = "loading.avif"
            check(source.getMangaUpdate(saved, list, true, false).manga.thumbnail_url == saved.thumbnail_url)
            if (strictMerge) {
                changedAuthor = true
                rejects("credits") { source.getMangaUpdate(title, list, true, true) }
                check(search().map { it.url }.toSet() == editions.keys)
            }
            check(browser.active == 0)
            println("Passed ${source.name} WebView edition search, delayed chapters and per-edition reader URLs.")
        } finally {
            if (strictMerge) prefs.change("merge_titles", false)
        }
    }
}
