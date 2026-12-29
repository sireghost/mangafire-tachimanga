package test.upgrades

import android.app.Application
import android.webkit.WebView
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.TransportFixture
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.getPreferenceKey
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.tachiyomi.ChildFirstClassLoader2
import test.mangafireweb.fireCatalog
import test.mangafireweb.fireReaderPage
import test.mangafireweb.fireSeriesPage
import test.sites.TestBrowser
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import java.io.File
import java.util.TimeZone

/**
 * Exercise the actual transition between two signed packages. The two
 * isolated loaders share host preferences. Only stored title and chapter
 * fields cross from the old extension to the new one.
 */
private data class Entry(val pkg: String, val jar: File, val code: Int, val version: String) {
    val slug = pkg.substringAfterLast('.')
    val fire = slug == "mangafireweb"
    val factory = pkg + if (fire) ".MangaFireFactory" else ".WebFactory"

    fun open(loader: ClassLoader): List<HttpSource> {
        val type = Class.forName(factory, true, loader)
        check(type.classLoader === loader)
        val factory = type.getConstructor().newInstance() as SourceFactory
        return factory.createSources().map { it as HttpSource }
    }
}

private fun store(file: File): Map<String, Entry> {
    val rows = JSONArray(file.readText().removePrefix("\uFEFF"))
    return (0 until rows.length()).map { i ->
        val row = rows.getJSONObject(i)
        val name = row.getString("apk")
        check(Regex("""tachiyomi-(all|en)\.[a-z]+-v1\.6\.\d+\.apk""").matches(name))
        val filename = name.removeSuffix(".apk") + ".jar"
        val jar = if (file.parentFile != null) File(file.parentFile, filename)
            else File("jar", filename).takeIf { it.isFile } ?: File("dist", filename)
        check(jar.isFile) { "Missing archived extension $jar" }
        Entry(row.getString("pkg"), jar, row.getInt("code"), row.getString("version"))
    }.associateBy { it.pkg }.also { check(it.isNotEmpty() && it.size == rows.length()) }
}

private fun HttpSource.preferences(app: Application): Map<String, Preference> {
    val screen = PreferenceScreen(app)
    screen.sharedPreferences = app.getSharedPreferences(getPreferenceKey(), 0)
    (this as ConfigurableSource).setupPreferenceScreen(screen)
    return screen.preferences.associateBy { it.key }
}

private fun SManga.stored() = SManga.create().also { row ->
    row.url = url
    row.title = title
    row.initialized = initialized
    row.author = author
    row.artist = artist
    row.thumbnail_url = thumbnail_url
    row.description = description
    row.status = status
    row.genre = genre
    row.memo = Json.parseToJsonElement(memo.toString()).jsonObject
}

private fun SChapter.stored() = SChapter.create().also { row ->
    row.url = url
    row.name = name
    row.chapter_number = chapter_number
    row.date_upload = date_upload
    row.scanlator = scanlator?.take(128)
    row.memo = Json.parseToJsonElement(memo.toString()).jsonObject
}

private val editions = mapOf(
    "en" to ("gb" to "English"), "fr" to ("fr" to "French"), "es" to ("es" to "Spanish"),
    "es-419" to ("mx" to "Spanish (LATAM)"), "ja" to ("jp" to "Japanese"),
    "pt" to ("pt" to "Portuguese"), "pt-BR" to ("br" to "Portuguese (Br)"),
)

private fun fixture(site: String, name: String) = File("tests/sites/$site/$name.html").readText()

private fun districtFixture(merge: Boolean) {
    val editions = if (merge) linkedMapOf(
        "river-uncensored" to "The River (Uncensored)", "river" to "The River",
        "river-official" to "The River (Official)",
    ) else mapOf("river" to "The River")
    val cards = editions.entries.joinToString("") { (slug, title) ->
        "<div class='page-item-detail'><div class='post-title'><a href='/series/$slug/'>$title</a></div></div>"
    }
    val series = fixture("district", "series")
    val reader = fixture("district", "reader")
    TransportFixture.reply = { incoming ->
        val path = incoming.url.encodedPath
        val slug = path.removePrefix("/series/").substringBefore('/')
        val body = when {
            path == "/series/" -> cards
            path == "/series/$slug/" -> series.replace("/series/river/", path).replace("The River", editions.getValue(slug))
            slug in editions && path.contains("chapter-") -> reader
            else -> error("Unknown fixture $path")
        }
        Response.Builder().request(incoming).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody()).build()
    }
}

private fun TestBrowser.load(slug: String, lang: String): String {
    when (slug) {
        "mangafireweb" -> {
            val (flag, language) = editions.getValue(lang)
            route = { url, tick ->
                when {
                    tick != 0 -> null
                    url.encodedPath == "/browse" -> fireCatalog(1)
                    "/chapter/" in url.encodedPath -> fireReaderPage((1..5).toList()).replace("data-src=", "src=")
                    else -> fireSeriesPage(1, 12, flag, language)
                }
            }
            return "Night 1"
        }
        "mangadistrictweb", "mangadistrictmergeweb" -> {
            districtFixture(slug == "mangadistrictmergeweb")
            route = { _, _ -> error("Unexpected WebView in direct mode") }
            return "The River"
        }
        "comixweb", "toongodweb" -> {
            val site = slug.removeSuffix("web")
            val titlePath = if (site == "comix") "/title/bb1-ocean" else "/webtoon/winter-traveler/"
            route = { url, tick ->
                val path = url.encodedPath
                if (tick != 0) null else fixture(site, when {
                    path == titlePath -> "series"
                    path.startsWith(titlePath) -> "reader"
                    else -> "archive"
                })
            }
            return if (site == "comix") "Ocean" else "Winter Traveler"
        }
        else -> error("Missing upgrade fixtures for $slug")
    }
}

private data class Saved(
    val id: Long, val manga: SManga, val chapters: List<SChapter>, val settings: Map<String, Any?>,
    val images: List<String?>, val titleUrl: String, val chapterUrl: String,
)

private fun savedPreferences(app: Application, source: HttpSource, entry: Entry): Map<String, Preference> {
    // The first two indexed MangaFire JARs predate the settings screen.
    // Still replay all their languages, chapter links and ordered pages.
    if (entry.fire && entry.code in 106008..106009) {
        check(source !is ConfigurableSource)
        return emptyMap()
    }
    val prefs = source.preferences(app)
    // Select a non-default preference without hiding releases.
    val setting = when {
        entry.fire -> prefs.getValue("targeted_search")
        "full_covers" in prefs -> prefs.getValue("full_covers")
        // Earlier MangaDistrict releases predate the cover setting.
        else -> prefs.getValue("rank")
    }
    check(setting.callChangeListener(false))
    setting.saveNewValue(false)
    check(setting.currentValue == false)
    return prefs
}

private suspend fun save(app: Application, source: HttpSource, entry: Entry, browser: TestBrowser): Saved {
    val title = browser.load(entry.slug, source.lang)
    val prefs = savedPreferences(app, source, entry)
    val manga = source.getPopularManga(1).mangas.single { it.title == title }
    if (entry.slug == "mangadistrictmergeweb") check(manga.url.startsWith("merged:"))
    val data = source.getMangaUpdate(manga, emptyList(), true, true)
    val chapters = data.chapters.map { it.stored() }
    check(chapters.isNotEmpty() && chapters.distinctBy { it.url }.size == chapters.size)
    val images = source.getPageList(chapters.first()).map { it.imageUrl }
    check(images.isNotEmpty() && images.none { it.isNullOrBlank() })
    return Saved(source.id, data.manga.stored(), chapters, prefs.mapValues { it.value.currentValue },
        images, source.getMangaUrl(data.manga), source.getChapterUrl(chapters.first()))
}

private suspend fun verify(app: Application, source: HttpSource, entry: Entry, saved: Saved, browser: TestBrowser) {
    browser.load(entry.slug, source.lang)
    val prefs = source.preferences(app)
    check(source.id == saved.id)
    if (entry.slug == "mangadistrictweb") check("merge_titles" !in prefs)
    for ((key, value) in saved.settings) {
        // The ordinary source retired this one setting in 1.6.13. Its
        // separate Merge sibling must never be enabled by an old switch.
        if (entry.slug == "mangadistrictweb" && entry.code < 106013 && key == "merge_titles") continue
        check(prefs.getValue(key).currentValue == value) { "Changed setting $key" }
    }
    val data = source.getMangaUpdate(saved.manga, saved.chapters, true, true)
    check(data.manga.url == saved.manga.url && data.manga.title == saved.manga.title)
    check(source.getMangaUrl(data.manga) == saved.titleUrl)
    val old = saved.chapters.associateBy { it.url }
    // Tachimanga keeps progress and download records by saved release URL.
    check(data.chapters.size == old.size && data.chapters.map { it.url }.toSet() == old.keys)
    for (row in data.chapters) {
        val before = old.getValue(row.url)
        check(row.chapter_number == before.chapter_number)
        check(row.scanlator == before.scanlator) { "Changed scanlator for ${row.url}" }
    }
    val selected = data.chapters.single { it.url == saved.chapters.first().url }
    check(source.getChapterUrl(selected) == saved.chapterUrl)
    check(source.getPageList(selected).map { it.imageUrl } == saved.images)
    val updated = source.getMangaUpdate(data.manga.stored(), data.chapters.map { it.stored() }, false, true)
    check(updated.chapters.map { it.url } == data.chapters.map { it.url })
    check(WebView.visited.size == WebView.destroyed && browser.active == 0)
    println("  ${source.lang}: ${saved.settings.size} settings, ${old.size} release links and ${saved.images.size} ordered pages")
}

fun main(args: Array<String>) = runBlocking {
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    val app = Application()
    Injekt.addSingleton(app)
    Injekt.addSingleton(NetworkHelper())
    val previous = store(File(args.first()))
    val current = store(File("index.min.json"))
    val selected = args.drop(1)
    var tested = 0
    TestBrowser().use { browser ->
        for ((key, old) in previous) {
            if (selected.isNotEmpty() && "all" !in selected && old.slug !in selected) continue
            val next = current.getValue(key)
            check(next.code >= old.code)
            if (next.code == old.code) continue
            println("Checking ${old.slug} ${old.version} -> ${next.version}")
            val saved = ChildFirstClassLoader2(arrayOf(old.jar.toURI().toURL())).use { loader ->
                browser.raw = false
                old.open(loader).associate { source -> source.lang to withTimeout(12_000) {
                    save(app, source, old, browser)
                } }
            }
            ChildFirstClassLoader2(arrayOf(next.jar.toURI().toURL())).use { loader ->
                browser.raw = true
                val installed = next.open(loader).associateBy { it.lang }
                for ((lang, book) in saved) withTimeout(12_000) {
                    verify(app, installed.getValue(lang), old, book, browser)
                }
            }
            tested++
        }
    }
    check(tested > 0) { "No selected version changed from the specified store revision." }
    println("Signed upgrade replay passed for $tested extensions.")
}
