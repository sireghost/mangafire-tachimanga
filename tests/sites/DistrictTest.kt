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
import okhttp3.HttpUrl
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import java.time.Instant

internal suspend fun district(source: HttpSource, prefs: Map<String, Preference>, factory: SourceFactory) {
    val home = "https://mangadistrict.com"
    val catalog = fixture("district", "catalog")
    val series = fixture("district", "series")
    val reader = fixture("district", "reader")
    val path = "/series/river/"
    val requests = mutableListOf<HttpUrl>()
    var html = catalog
    var redirect: String? = null
    var status = 200
    var retryAfter: String? = null
    var mismatch = false
    val before = WebView.visited.size
    val strictMerge = source.name == "MangaDistrict Merge"
    if (strictMerge) {
        check(prefs.getValue("merge_titles").currentValue == true)
        // Keep the baseline search assertions focused on the unchanged source
        // behavior. The dedicated merge checks run after the baseline suite.
        prefs.change("merge_titles", false)
    }
    val mergeOfficial = series.replace("/series/river/", "/series/river-official/")
        .replace("The River", "The River (Official)")
    val mergeUncensored = series.replace("/series/river/", "/series/river-uncensored/")
        .replace("The River", "The River (Uncensored)")
    val mergeCatalog = catalog.replace(
        "</body>",
        "<div class='page-item-detail'><div class='item-thumb'><a href='/series/river-official/'>" +
            "<img src='https://cdn.mangadistrict.com/thumbnail/river-official.webp'></a></div>" +
            "<div class='post-title'><a href='/series/river-official/'>The River (Official)</a></div></div>" +
            "<div class='page-item-detail'><div class='item-thumb'><a href='/series/river-uncensored/'>" +
            "<img src='https://cdn.mangadistrict.com/thumbnail/river-uncensored.webp'></a></div>" +
            "<div class='post-title'><a href='/series/river-uncensored/'>The River (Uncensored)</a></div></div></body>",
    )
    val mismatchUncensored = mergeUncensored.replace("Writer A", "Different Writer")
    val titleDataCatalog = mergeCatalog.replace(
        "</body>",
        "<div class='page-item-detail'><div class='item-thumb'><a href='/series/river-1994/'>" +
            "<img src='https://cdn.mangadistrict.com/thumbnail/river-1994.webp'></a></div>" +
            "<div class='post-title'><a href='/series/river-1994/'>The River (1994)</a></div></div></body>",
    )
    TransportFixture.reply = { incoming ->
        check(incoming.method == "GET" && incoming.header("Referer") == "$home/")
        check(incoming.url.host == "mangadistrict.com")
        requests.add(incoming.url)
        val final = redirect?.let { incoming.newBuilder().url(it).build() } ?: incoming
        val body = when {
            strictMerge && html == mergeCatalog && incoming.url.encodedPath == "/series/river/" -> series
            strictMerge && incoming.url.encodedPath.startsWith("/series/river-official") -> mergeOfficial
            strictMerge && incoming.url.encodedPath.startsWith("/series/river-uncensored") ->
                if (mismatch) mismatchUncensored else mergeUncensored
            incoming.url.queryParameter("adult") == "1" && incoming.url.queryParameter("s") == "The River" -> catalog
            else -> html
        }
        Response.Builder().request(final).protocol(Protocol.HTTP_1_1).code(status).message("Test")
            .apply { retryAfter?.let { header("Retry-After", it) } }
            .body(body.toResponseBody()).build()
    }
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
    html = catalog.replace(
        "data-default-src=\"https://cdn.mangadistrict.com/thumbnail/river.webp\"",
        "data-srcset=\"https://cdn.mangadistrict.com/thumbnail/river-350.webp 350w, " +
            "https://cdn.mangadistrict.com/thumbnail/river-700.webp 700w\" " +
            "data-default-src=\"https://cdn.mangadistrict.com/thumbnail/river-350.webp\"",
    )
    val srcsetCover = source.getPopularManga(1)
    check(srcsetCover.mangas.single { it.url == path }.thumbnail_url ==
        "https://cdn.mangadistrict.com/thumbnail/river-700.webp")
    html = catalog
    source.getPopularManga(2)
    check(requests.last().toString() == "$home/series/page/2/?m_orderby=views")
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
    for (term in listOf("[R-18]The River(Official)", "The River (Lezhin Official)", "The River (Official Uncensored)")) {
        source.getSearchManga(1, term, FilterList())
        check(requests.last().queryParameter("s") == "The River")
    }
    source.getSearchManga(1, "The River (Season 2)", FilterList())
    check(requests.last().queryParameter("s") == "The River (Season 2)")
    prefs.change("edition", "")
    html = "<main>No matches found. Try a different search.</main>"
    val empty = source.getSearchManga(1, "Unknown", FilterList())
    check(empty.mangas.isEmpty() && !empty.hasNextPage)
    val fallbackStart = requests.size
    val adultFallback = source.getSearchManga(1, "The River", FilterList())
    check(adultFallback.mangas.first().title == "The River")
    check(requests.drop(fallbackStart).map { it.queryParameter("adult") } == listOf(null, "1"))
    html = catalog.replace(">The River<", ">Unrelated Title<")
    val exactAdultStart = requests.size
    val exactAdult = source.getSearchManga(1, "The River", FilterList())
    check(exactAdult.mangas.any { it.title == "The River" })
    check(requests.drop(exactAdultStart).map { it.queryParameter("adult") } == listOf(null, "1"))
    html = catalog
    if (strictMerge) {
        prefs.change("merge_titles", true)
        html = mergeCatalog
        val merged = source.getSearchManga(1, "The River", FilterList())
        val mergedTitle = merged.mangas.single { it.url.startsWith("merged:") }
        check(merged.mangas.size == 2 && mergedTitle.title == "The River")
        check(mergedTitle.url == "merged:/series/river/|/series/river-official/|/series/river-uncensored/")
        val mergedUpdate = source.getMangaUpdate(mergedTitle, emptyList(), true, true)
        check(mergedUpdate.chapters.size == 12)
        check(mergedUpdate.chapters.count { it.scanlator.orEmpty().startsWith("Official") } == 4)
        check(mergedUpdate.chapters.count { it.scanlator.orEmpty().startsWith("Uncensored") } == 4)
        check(mergedUpdate.chapters.count { it.scanlator.orEmpty().startsWith("Unlabeled") } == 4)
        html = titleDataCatalog
        val titleData = source.getSearchManga(1, "The River", FilterList())
        check(titleData.mangas.any { it.url == "/series/river-1994/" })
        html = titleDataCatalog.replace(
            "The River (1994)", "The River (Official Release)",
        )
        val titleText = source.getSearchManga(1, "The River", FilterList())
        check(titleText.mangas.any { it.url == "/series/river-1994/" })
        html = mergeCatalog
        mismatch = true
        val separate = source.getSearchManga(1, "The River", FilterList())
        check(separate.mangas.size == 4 && separate.mangas.all { !it.url.startsWith("merged:") })
        mismatch = false
        prefs.change("merge_titles", false)
        html = catalog
    }
    html = "<main>Unexpected layout</main>"
    rejects("catalog") { source.getLatestUpdates(1) }
    println("Passed MangaDistrict settings, filter combinations, edition tags, covers, duplicate cards and empty results.")

    html = series
    val direct = source.getSearchManga(1, "$home${path}chapter-0/?from=search", FilterList()).mangas.single()
    check(direct.url == path && direct.initialized && direct.status == SManga.COMPLETED)
    check(direct.author == "Writer A" && direct.artist == "Painter B, Artist C" && direct.genre == "Adventure, Manhwa")
    check(direct.description == "First line.\n\nSecond paragraph.")
    check(source.getMangaUrl(direct) == "$home$path")
    html = series.replace(
        "</body>",
        "<div class='mtp-cover'><img data-mature-static='https://cdn.mangadistrict.com/thumbnail/river-full.webp' " +
            "data-default-src='https://cdn.mangadistrict.com/thumbnail/river.webp'></div></body>",
    )
    val fullCover = source.getSearchManga(1, "$home$path", FilterList()).mangas.single()
    check(fullCover.thumbnail_url == "https://cdn.mangadistrict.com/thumbnail/river-full.webp")
    prefs.change("full_covers", false)
    val smallCover = source.getSearchManga(1, "$home$path", FilterList()).mangas.single()
    check(smallCover.thumbnail_url == "https://cdn.mangadistrict.com/thumbnail/river.webp")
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
    html = series
    check(source.getMangaUpdate(direct, chapters, true, false).chapters === chapters)
    html = series.replace("2024-02-29", "2023-02-29").replace("2024-01-31", "2024-01-31T12:15:00Z")
    val differentDates = source.getMangaUpdate(direct, chapters, false, true).chapters
    check(differentDates.first().date_upload == 0L)
    check(differentDates[1].date_upload == Instant.parse("2024-02-01T00:00:00Z").toEpochMilli())
    check(differentDates[2].date_upload == Instant.parse("2024-01-31T00:00:00Z").toEpochMilli())
    for ((title, label) in listOf("The River (Official)" to "Official edition",
         "The River (Uncensored Fan Edition)" to "Fan edition", "The River (Unofficial)" to "Unofficial edition",
         "The River (Uncensored)" to null, "The Official River" to null)) {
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

    html = reader
    val pages = source.getPageList(chapters.first())
    check(requests.last().queryParameter("style") == "list")
    check(pages.map { it.index } == listOf(0, 1, 2))
    check(pages[1].imageUrl == "https://cdn.mangadistrict.com/images/second.webp?a=1&b=2")
    check(pages.all { source.image(it).header("Referer") == "$home/" })
    html = reader.replace("image-1\"", "image-3\"")
    rejects("incomplete") { source.getPageList(chapters.first()) }
    html = reader.replace("</body>", "<select id='single-pager'>" + "<option></option>".repeat(9) + "</select></body>")
    rejects("List style") { source.getPageList(chapters.first()) }
    html = reader.replace("https://cdn.mangadistrict.com/images/first.jpg", "https://invalid.example/bad")
    rejects("page 1") { source.getPageList(chapters.first()) }
    html = "<form class='post-password-form'></form>"
    rejects("requires access") { source.getPageList(chapters.first()) }
    for (bad in listOf("/series/river/../", "/series/river/%2e%2e/", "/series/river/x%2Fy/", "/series/page/2/")) {
        rejects("Invalid") { source.getPageList(SChapter.create().apply { this.url = bad }) }
    }
    check(WebView.visited.size == before)
    html = "<main>No matches found</main>"
    for (code in listOf(401, 403, 404, 410, 429, 500, 503)) {
        status = code
        rejects("HTTP $code") { source.getSearchManga(1, "The River", FilterList()) }
    }
    status = 429
    retryAfter = "1"
    rejects("wait") { source.getLatestUpdates(1) }
    val refusedAt = requests.size
    rejects("wait") { source.getPopularManga(1) }
    check(requests.size == refusedAt)
    kotlinx.coroutines.delay(1050)
    status = 200
    retryAfter = null
    html = catalog
    check(source.getPopularManga(1).mangas.size == 2 && requests.size == refusedAt + 1)
    println("Passed MangaDistrict HTTP errors and Retry-After handling for queued migrations.")
    TransportFixture.reply = { error("Unexpected network access after enabling WebView") }
    prefs.change("web_view", true)
    reply(JSONObject("""{"items":[{"url":"/series/river/","title":"The River"}],"next":false}"""))
    check(source.getPopularManga(1).mangas.single().url == path && WebView.visited.last() == "$home/series/?m_orderby=views")
    println("Passed MangaDistrict page order, request headers, unsafe links, access notices and WebView fallback.")
}
