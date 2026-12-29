package test.host

import android.webkit.WebView
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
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
    fun queue(rows: IntProgression, address: String = path, link: (Int) -> String = ::url) {
        val info = JSONObject().put("url", address).put("title", "River")
        val releases = JSONArray(rows.map { JSONObject().put("url", link(it)).put("number", "Ch. $it") })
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
    // Two missing releases can be concealed by two or more new ones.
    queue(3..12)
    queue(1..11)
    check(refresh() == (1..11).map(::url)) { "${source.name} accepted a transient replacement at the same count" }
    queue(3..13)
    queue(1..13)
    check(refresh() == (1..13).map(::url)) { "New releases concealed missing saved chapters" }
    queue(3..12)
    queue(4..13)
    refuse()
    queue(1..8)
    queue(3..12)
    refuse()
    queue(3..12)
    queue(12 downTo 3)
    check(refresh() == (12 downTo 3).map(::url)) { "Consistent replacements can be reordered" }
    check(WebView.visited.size == before + 22)
    // Reordering and one replacement out of ten do not need a second load.
    queue(10 downTo 1)
    check(refresh() == (10 downTo 1).map(::url))
    queue(2..12)
    check(refresh() == (2..12).map(::url))
    check(WebView.visited.size == before + 24)
    if (path.startsWith("/title/")) {
        val renamed = path.replace("river", "brook")
        queue(1..10, renamed) { url(it).replace(path, renamed).replace("-chapter-", "-updated-") }
        check(refresh() == saved.map { it.url })
        check(WebView.visited.size == before + 25) { "Stable release IDs must survive renames without a retry" }
    }
    // Sharing a network request must not let one caller's saved list
    // determine whether other callers accept the same response.
    val concurrent = WebView.visited.size
    val newer = (3..12).map { n -> SChapter.create().apply { url = url(n); name = "Ch. $n" } }
    val current = async(start = CoroutineStart.UNDISPATCHED) {
        source.getMangaUpdate(manga, newer, false, true).chapters.map { it.url }
    }
    val waiting = List(3) { async(start = CoroutineStart.UNDISPATCHED) { refresh() } }
    check(WebView.visited.size == concurrent + 1)
    queue(3..12)
    queue(1..12)
    check(current.await() == (3..12).map(::url))
    for (pending in waiting) check(pending.await() == (1..12).map(::url))
    check(WebView.visited.size == concurrent + 2)
    check(WebView.replies.isEmpty())
    check(saved.map { it.url } == (1..10).map(::url))
    println("Passed checks of missing and replaced chapter links for ${source.name}.")
}
