package test.host

import android.webkit.WebView
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

// Each reply claims to be a complete list, without any error or loading flag.
suspend fun checkShortChapterList(source: HttpSource) = withTimeout(12_000L) {
    val path = when (source.name) {
        "MangaFire Web", "Comix Web" -> "/title/ab12-river"
        "ToonGod Web" -> "/webtoon/river/"
        else -> "/series/river/"
    }
    val manga = SManga.create().apply { url = path; title = "River" }
    fun url(n: Int) = when (source.name) {
        "MangaFire Web" -> "$path/chapter/c$n"
        "Comix Web" -> "$path/$n-chapter-$n"
        else -> path + "chapter-$n/"
    }
    val saved = (1..10).map { n -> SChapter.create().apply { url = url(n); name = "Ch. $n" } }
    fun queue(rows: IntRange, address: String = path) {
        val info = JSONObject().put("url", address).put("title", "River")
        val releases = JSONArray(rows.map { JSONObject().put("url", url(it)).put("number", "Ch. $it") })
        val data = JSONObject().put("state", "done").put("info", info).put("chapters", releases)
        WebView.replies.add("ready")
        WebView.replies.add(data.toString())
    }
    suspend fun refresh() = source.getMangaUpdate(manga, saved, false, true).chapters.map { it.url }
    suspend fun refuse() {
        try {
            refresh()
            error("A conflicting or invalid chapter list was accepted")
        } catch (e: IOException) {
            check(!e.message.isNullOrBlank())
        }
        check(WebView.replies.isEmpty())
    }
    check(WebView.replies.isEmpty())
    val before = WebView.visited.size
    queue(1..9)
    check(refresh() == (1..9).map(::url))
    check(WebView.visited.size == before + 1)
    queue(1..8)
    queue(1..10)
    check(refresh() == saved.map { it.url }) { "${source.name} accepted a transient 20% drop" }
    check(WebView.visited.size == before + 3)
    queue(1..3)
    queue(1..3)
    check(refresh() == (1..3).map(::url)) { "A confirmed removal must remain possible" }
    queue(1..3)
    queue(2..4)
    refuse()
    queue(1..2)
    queue(1..4)
    refuse()
    queue(1..2, path.replace("ab12", "xy34").replace("river", "other"))
    refuse()
    queue(1..2)
    WebView.replies.add("ready")
    WebView.replies.add("""{"state":"error","message":"Website unavailable"}""")
    refuse()
    check(WebView.visited.size == before + 12)
    check(saved.map { it.url } == (1..10).map(::url))
    println("Passed one-time checks of unexpectedly short chapter lists for ${source.name}.")
}
