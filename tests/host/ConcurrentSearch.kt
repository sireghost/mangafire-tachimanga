package test.host

import android.webkit.WebView
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Drive the real source through the host's delayed WebView callback. */
suspend fun checkConcurrentSearch(source: HttpSource, path: String) = withTimeout(8_000L) {
    val start = CoroutineStart.UNDISPATCHED
    val before = WebView.visited.size
    fun respond(title: String = "Example") {
        val item = JSONObject().put("title", title).put("url", path)
        WebView.replies.add("ready")
        WebView.replies.add(JSONObject().put("state", "done").put("items", JSONArray().put(item)).toString())
    }
    val imports = List(8) { n -> async(start = start) {
        val term = if (n % 2 == 0) "Example" else "[18+] Example (Official)"
        val filters = if (n % 3 == 0) FilterList() else source.getFilterList()
        source.getSearchManga(1, term, filters).mangas.single()
    } }
    check(WebView.visited.size == before + 1)
    imports.last().cancelAndJoin()
    respond()
    val items = imports.dropLast(1).map { it.await() }
    check(items.all { it.title == "Example" })
    items.first().title = "Renamed"
    check(items.drop(1).all { it.title == "Example" })
    check(WebView.visited.size == before + 1)

    // Cancelling the caller that opened the WebView leaves one replacement
    // request for the remaining callers, with no dangling WebView or promise.
    val shared = List(4) { async(start = start) { source.getLatestUpdates(1) } }
    check(WebView.visited.size == before + 2)
    shared.first().cancelAndJoin()
    respond("After cancellation")
    check(shared.drop(1).all { it.await().mangas.single().title == "After cancellation" })
    check(WebView.visited.size == before + 3)

    // A site refusal must reach everyone already waiting. An explicit
    // refresh after that failure must go back to the site.
    val refused = List(3) { async(start = start) {
        try {
            source.getPopularManga(1)
            false
        } catch (e: IOException) {
            e.message?.contains("Access notice") == true
        }
    } }
    WebView.replies.add("ready")
    WebView.replies.add("""{"state":"error","message":"Access notice"}""")
    check(refused.all { it.await() })
    respond("New result")
    check(source.getPopularManga(1).mangas.single().title == "New result")
    check(WebView.visited.size == before + 5)

    val custom = source.getFilterList()
    val rating = custom.filterIsInstance<Filter.Select<*>>().single { it.name == "Content rating" }
    rating.state = rating.displayValues.indexOfFirst { it in setOf("Exclude 18+", "Safe only") }
    check(rating.state >= 0)
    val normal = async(start = start) { source.getSearchManga(1, "Example", FilterList()) }
    val restricted = async(start = start) { source.getSearchManga(1, "Example", custom) }
    check(WebView.visited.size == before + 7 && WebView.visited.takeLast(2).distinct().size == 2)
    normal.cancelAndJoin()
    restricted.cancelAndJoin()
    check(WebView.visited.size == WebView.destroyed && WebView.replies.isEmpty())
    checkConcurrentReads(source, path)
    println("Passed concurrent imports, rating isolation, independent results, cancellation and retry for ${source.name}.")
}

private suspend fun checkConcurrentReads(source: HttpSource, path: String) = withTimeout(4_000L) {
    val start = CoroutineStart.UNDISPATCHED
    val before = WebView.visited.size
    val series = if (path.startsWith("/title/")) path.trimEnd('/') else path
    val chapter = when (source.name) {
        "MangaFire Web" -> "$series/chapter/abc"
        "Comix Web" -> "$series/123-chapter-1"
        else -> "${series}chapter-1/"
    }
    val artwork = when (source.name) {
        "MangaFire Web" -> "https://mfcdn.nl/mf/page-1.webp"
        "Comix Web" -> "https://abc.example.site/hi/page1"
        "ToonGod Web" -> "https://i.tngcdn.com/example/1.jpg"
        else -> "https://cdn.mangadistrict.com/example/1.jpg"
    }
    fun deliver(payload: JSONObject) {
        WebView.replies.add("ready")
        WebView.replies.add(payload.put("state", "done").toString())
    }
    val book = SManga.create().apply { title = "Example"; url = series }
    val loading = List(5) { async(start = start) { source.getMangaUpdate(book, emptyList(), true, true) } }
    check(WebView.visited.size == before + 1)
    val info = JSONObject().put("title", "Example").put("url", series)
    val release = JSONObject().put("url", chapter).put("number", "Ch.1").put("name", "First")
    deliver(JSONObject().put("info", info).put("chapters", JSONArray().put(release)))
    val refreshed = loading.map { it.await() }
    check(refreshed.all { it.chapters.single().url == chapter })
    refreshed.first().chapters.single().name = "Edited"
    check(refreshed.drop(1).all { it.chapters.single().name != "Edited" })

    val saved = SChapter.create().apply { url = chapter }
    val readers = List(6) { async(start = start) { source.getPageList(saved) } }
    check(WebView.visited.size == before + 2)
    readers.last().cancelAndJoin()
    deliver(JSONObject().put("pages", JSONArray().put(artwork)))
    val pages = readers.dropLast(1).map { it.await().single() }
    check(pages.all { it.index == 0 && it.imageUrl == artwork })
    check(pages[0] !== pages[1])
    // A later open always obtains fresh image links.
    deliver(JSONObject().put("pages", JSONArray().put("$artwork?v=2")))
    check(source.getPageList(saved).single().imageUrl == "$artwork?v=2")
    check(WebView.visited.size == before + 3 && WebView.visited.size == WebView.destroyed)
    check(WebView.replies.isEmpty())
}
