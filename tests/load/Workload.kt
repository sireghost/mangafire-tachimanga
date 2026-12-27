package test.load

import android.app.Application
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import java.lang.management.ManagementFactory
import java.lang.reflect.Proxy
import java.util.Locale
import java.util.TimeZone

/**
 * Repeated offline updates through the published source classes. Supply
 * pre-parsed local responses at the Browser interface to isolate the work
 * between collecting a page and returning the updated list to Tachimanga.
 * This measures JVM object allocation and mapping, never site or iPhone speed.
 */
private class Workload(private val slug: String, private val size: Int) {
    private val fire = slug == "mangafireweb"
    private val comix = slug == "comixweb"
    private val merge = slug == "mangadistrictmergeweb"
    private val district = slug == "mangadistrictweb" || merge
    private val incremental = comix || fire
    private val prefix = when {
        district -> "/series/river/"
        fire || comix -> "/title/bb1-river"
        else -> "/webtoon/river/"
    }
    private val editions = if (merge) listOf("", " (Official)", " (Uncensored)") else listOf("")
    private val paths = if (merge) listOf(prefix, "/series/river-official/", "/series/river-uncensored/")
        else listOf(prefix)
    private val catalog = JSONObject().put("items", JSONArray(paths.mapIndexed { i, path ->
        JSONObject().put("title", "River" + editions[i]).put("url", path)
    })).put("next", false)
    private fun link(path: String, chapter: Int): String = when {
        fire -> path + "/chapter/ch" + chapter
        comix -> path + "/" + (100_000 + chapter) + "-chapter-" + chapter
        else -> path + "chapter-" + chapter + "/"
    }
    private var calls = 0
    private var shortcuts = 0
    private val responses = mutableMapOf<String, JSONObject>()

    private fun list(i: Int, extra: Int = 0, reuse: Boolean = false): JSONObject {
        val path = paths[i]
        val total = size + extra
        val order = total downTo (if (reuse) size - 19 else 1)
        val info = JSONObject().put("title", "River" + editions[i]).put("url", path)
            .put("author", "Writer").put("artist", "Painter").put("status", "Ongoing")
        val response = JSONObject().put("info", info).put("resume", if (reuse) 20 else 0)
        if (comix) response.put("total", total)
        if (district) {
            val urls = JSONArray()
            val names = JSONArray()
            val dates = JSONArray()
            val groups = JSONArray()
            order.forEach { n ->
                urls.put(link(path, n))
                names.put("Chapter " + n)
                dates.put(if (n > size - 4) "3 hours ago" else "2025-01-02")
                groups.put(if (n % 5 == 0) "River Scans" else "")
            }
            return response.put("chapterUrls", urls).put("chapterNames", names)
                .put("chapterDates", dates).put("chapterGroups", groups)
        }
        val chapters = JSONArray()
        order.forEach { n ->
            chapters.put(JSONObject().put("url", link(path, n)).put("number", "Ch. " + n)
                .put("date", if (n > size - 4) "3 hours ago" else "2025-01-02")
                .put("scanlator", if (n % 5 == 0) "River Scans" else "").put("official", n % 2 == 0))
        }
        return response.put("chapters", chapters)
    }

    private var extra = 0
    private fun respond(url: String, query: JSONObject): JSONObject {
        calls++
        if (query.getString("action") == "catalog") return catalog
        check(query.getString("action") == "series")
        val index = paths.indexOfFirst { url.endsWith(it) }
        check(index >= 0)
        val reuse = query.has("previous")
        if (reuse) {
            shortcuts++
            check(incremental && query.getJSONArray("previous").getString(0) == link(prefix, size))
        }
        return responses.getOrPut("$index|$extra|$reuse") { list(index, extra, reuse) }
    }

    private fun newSource(): HttpSource {
        val lang = if (fire) "all" else "en"
        val pkg = "eu.kanade.tachiyomi.extension.$lang.$slug"
        val browser = Class.forName("$pkg.Browser")
        val transport = Proxy.newProxyInstance(browser.classLoader, arrayOf(browser)) { _, method, args ->
            check(method.name == "read")
            respond(args[0] as String, args[1] as JSONObject)
        }
        if (!fire) return Class.forName("$pkg.WebSource").getConstructor(browser).newInstance(transport) as HttpSource
        val edition = Class.forName("$pkg.Edition")
        return Class.forName("$pkg.MangaFire").getConstructor(edition, browser)
            .newInstance(edition.enumConstants!!.first(), transport) as HttpSource
    }

    suspend fun run(cycles: Int) {
        val source = newSource()
        val title = source.getSearchManga(1, "River", FilterList()).mangas.single()
        val loaded = source.getMangaUpdate(title, emptyList(), true, true)
        val initial = loaded.chapters
        check(initial.size == size * paths.size)
        val keys = initial.map { it.url }
        val dates = initial.map { it.date_upload }
        val groups = initial.map { it.scanlator }
        check(keys.toSet().size == keys.size)
        check(keys.toSet() == paths.flatMap { path -> (1..size).map { link(path, it) } }.toSet())
        check(initial.all { it.date_upload > 0 && it.chapter_number in 1f..size.toFloat() })
        check(calls == if (merge) 4 else 2) { "Unexpected duplicate first-open request" }
        if (merge) check(initial.mapNotNull { it.scanlator }.distinct().size >= 3)
        println("$slug first open: $calls local responses for " + keys.size + " releases")
        val measurements = LongArray(cycles)
        val allocations = LongArray(cycles)
        val bean = ManagementFactory.getPlatformMXBean(com.sun.management.ThreadMXBean::class.java)
        val thread = Thread.currentThread().id
        val start = System.currentTimeMillis()
        repeat(30 + cycles) { index ->
            val memory = bean.getThreadAllocatedBytes(thread)
            val then = System.nanoTime()
            val refreshed = source.getMangaUpdate(title, initial, false, true).chapters
            val elapsed = System.nanoTime() - then
            val allocated = bean.getThreadAllocatedBytes(thread) - memory
            if (index >= 30) {
                measurements[index - 30] = elapsed
                allocations[index - 30] = allocated
            }
            check(refreshed.size == keys.size)
            for (i in refreshed.indices) {
                check(refreshed[i].url == keys[i] && initial[i].url == keys[i])
                check(refreshed[i].date_upload == dates[i] && initial[i].date_upload == dates[i])
                check(refreshed[i].scanlator == groups[i] && initial[i].scanlator == groups[i])
            }
        }
        check(calls == (if (merge) 4 else 2) + (cycles + 30) * paths.size)
        if (incremental) check(shortcuts == cycles + 30)
        extra = 1
        val latest = source.getMangaUpdate(title, initial, false, true).chapters
        check(latest.size == keys.size + paths.size && latest.drop(paths.size).map { it.url } == keys)
        check(latest.take(paths.size).all { it.chapter_number == size + 1f })
        measurements.sort()
        allocations.sort()
        println(String.format(Locale.ROOT, "%s checked %,d rows in %,d refreshes (%d ms), " +
            "p50 %.3f ms, p95 %.3f ms, median allocated %.3f MiB",
            slug, cycles.toLong() * keys.size, cycles, System.currentTimeMillis() - start,
            measurements[cycles / 2] / 1e6, measurements[cycles * 95 / 100] / 1e6, allocations[cycles / 2] / 1048576.0))
    }
}

fun main(args: Array<String>) = runBlocking {
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    Injekt.addSingleton(Application())
    Injekt.addSingleton(NetworkHelper())
    val size = if (args[0] == "mangadistrictmergeweb") 833 else 2499
    val cycles = args[1].toInt().also { require(it > 0) }
    Workload(args[0], size).run(cycles)
}
