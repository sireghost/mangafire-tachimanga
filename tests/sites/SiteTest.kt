package test.sites

import android.app.Application
import android.webkit.WebView
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.getPreferenceKey
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.tachiyomi.ChildFirstClassLoader
import org.tachiyomi.ChildFirstClassLoader2
import test.host.checkConcurrentSearch
import test.host.checkShortChapterList
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import java.io.File
import java.io.IOException
import java.net.URLClassLoader
import java.util.TimeZone
import java.util.jar.JarFile

internal fun fixture(site: String, name: String) = File("tests/sites/$site/$name.html").readText()

internal fun FilterList.select(name: String, value: String) {
    val item = filterIsInstance<Filter.Select<*>>().single { it.name == name }
    item.state = item.displayValues.indexOf(value).also { check(it >= 0) { "$value not found in $name" } }
}

internal fun FilterList.choose(group: String, vararg labels: String) {
    val items = filterIsInstance<Filter.Group<*>>().single { it.name == group }.state.filterIsInstance<Filter.CheckBox>()
    for (name in labels) items.single { it.name == name }.state = true
}

internal fun FilterList.textField(name: String, value: String) {
    filterIsInstance<Filter.Text>().single { it.name == name }.state = value
}

internal fun Map<String, Preference>.change(key: String, value: Any) {
    val item = getValue(key)
    check(item.callChangeListener(value))
    item.saveNewValue(value)
    check(item.currentValue == value)
}

internal fun HttpSource.image(page: Page): Request {
    val request = HttpSource::class.java.getDeclaredMethod("imageRequest", Page::class.java).apply { isAccessible = true }
    return request.invoke(this, page) as Request
}

internal suspend fun rejects(message: String = "", block: suspend () -> Any?) {
    try {
        block()
        error("Expected failure: $message")
    } catch (e: IOException) {
        check(!e.message.isNullOrBlank() && e.message!!.contains(message, true)) { "Unexpected error: $e" }
    }
}

internal fun reply(data: JSONObject, quoted: Boolean = false) {
    WebView.replies.add(JSONObject.quote("ready"))
    val response = data.put("state", "done").toString()
    WebView.replies.add(if (quoted) JSONObject.quote(response) else response)
}

private suspend fun simulatedBrowser(source: HttpSource, slug: String) = coroutineScope {
    val count = WebView.destroyed
    val imageCount = WebView.imageLoading.size
    check(WebView.replies.isEmpty())
    val path = if (source.name == "Comix Web") "/title/x1-river/1234-chapter-1"
        else if (source.name == "ToonGod Web") "/webtoon/river/chapter-1/" else "/series/river/chapter-1/"
    val first = launch(start = CoroutineStart.UNDISPATCHED) { source.getLatestUpdates(1) }
    val second = launch(start = CoroutineStart.UNDISPATCHED) { source.getPopularManga(1) }
    val queued = launch(start = CoroutineStart.UNDISPATCHED) { source.getPopularManga(2) }
    val chapter = eu.kanade.tachiyomi.source.model.SChapter.create().apply { url = path }
    val reader = launch(start = CoroutineStart.UNDISPATCHED) { source.getPageList(chapter) }
    check(WebView.visited.size == count + 3 && WebView.visited.last().substringBefore('?').endsWith(path))
    check(WebView.imageLoading.drop(imageCount).contains(false))
    check(WebView.imageLoading.drop(imageCount).contains(true))
    listOf(queued, reader, second, first).forEach { it.cancelAndJoin() }
    check(WebView.destroyed == count + 3)
    WebView.replies.add("null")
    WebView.replies.add("ready")
    WebView.replies.add("""{"state":"wait","progress":"catalog","retryMs":1}""")
    WebView.replies.add("""{"state":"error","message":"Open in WebView"}""")
    rejects("Open in WebView") { source.getPopularManga(1) }
    check(WebView.scripts.last().contains("window.__sourceRead()"))
    val executed = WebView.scripts.takeLast(3)
    File("build/tests/$slug-scripts.json").writeText(JSONObject().put("ready", executed[0])
        .put("install", executed[1]).put("next", executed[2]).toString())
    reply(JSONObject("""{"items":[],"next":true}"""), quoted = true)
    check(!source.getPopularManga(1).hasNextPage)
    check(WebView.destroyed == count + 5 && WebView.replies.isEmpty())
    // Tachimanga can call onReceiveValue(null) during a document reload.
    // If the previous interpreter is gone the parser must be installed again.
    WebView.replies.add(null)
    WebView.replies.add("ready")
    WebView.replies.add("""{"state":"wait","progress":"opening","retryMs":1}""")
    WebView.replies.add(null)
    reply(JSONObject("""{"items":[],"next":false}"""))
    check(source.getPopularManga(1).mangas.isEmpty())
    check(WebView.scripts.takeLast(6) == listOf(executed[0], executed[0], executed[1], executed[2], executed[0], executed[1]))
    check(WebView.destroyed == count + 6 && WebView.replies.isEmpty())
}

private suspend fun testSite(slug: String, spec: JSONObject, app: Application) {
    val pkg = "eu.kanade.tachiyomi.extension.en.$slug"
    val name = "tachiyomi-en.$slug-v${spec.getString("version")}.jar"
    val jar = File("jar", name).takeIf { it.isFile } ?: File("dist", name)
    val store = JSONArray(File("index.min.json").readText())
    val listing = (0 until store.length()).map { store.getJSONObject(it) }.single { it.getString("pkg") == pkg }
    check(listing.getString("lang") == "en" && listing.getString("version") == spec.getString("version"))
    check(listing.getString("apk") == jar.nameWithoutExtension + ".apk")
    val advertised = listing.getJSONArray("sources").also { check(it.length() == 1) }.getJSONObject(0)
    val urls = arrayOf(jar.toURI().toURL())
    // Test the three loader policies supported by PackageTools. The signed
    // extensions must be absent from the parent class path for this test.
    for (loader in listOf(URLClassLoader(urls), ChildFirstClassLoader(urls), ChildFirstClassLoader2(urls))) loader.use {
        val type = Class.forName("$pkg.WebFactory", false, loader)
        check(type.classLoader === loader) { "Source shadowed by a class on the test class path." }
        check(File(requireNotNull(type.protectionDomain).codeSource.location.toURI()).canonicalFile == jar.canonicalFile)
        JarFile(jar, true).use { archive ->
            for (file in archive.entries()) {
                if (!file.name.endsWith(".class")) continue
                val name = file.name.removeSuffix(".class").replace('/', '.')
                val clazz = Class.forName(name, false, loader)
                check(clazz.classLoader === loader)
                // Force the host to resolve method signatures before a user reaches that feature.
                clazz.declaredMethods
            }
        }
        val factory = type.getConstructor().newInstance() as SourceFactory
        val source = factory.createSources().single() as HttpSource
        check(source.id.toString() == spec.getString("id") && source.name == spec.getString("name"))
        check(source.lang == "en" && source.baseUrl == spec.getString("home") && source.supportsLatest)
        check(source.id.toString() == advertised.getString("id") && source.lang == advertised.getString("lang"))
        check(source.name == advertised.getString("name") && source.baseUrl == advertised.getString("baseUrl"))
        // GetCatalogueSource disables direct image delivery for custom image requests.
        check(source.javaClass.superclass == HttpSource::class.java)
        check(source.javaClass.declaredMethods.none { it.name == "imageRequest" })
        check(source.client.interceptors.isEmpty() && source.client.networkInterceptors.isEmpty())
        val imageUrl = source.baseUrl + "/cover.jpg"
        val example = source.image(Page(0, "", imageUrl))
        check(example.method == "GET" && example.url.toString() == imageUrl && example.headers == source.headers)
        val parser = Class.forName("$pkg.EmbeddedKt", true, loader).getField("PARSER").get(null) as String
        val window = if (slug == "comixweb") File("web/PageWindow.js").readText() + "\n" else ""
        val expected = File("web/ResponsiveImages.js").readText() + "\n" + File("web/ReaderCore.js").readText() +
            "\n" + window + File("web/${spec.getString("parser")}.js").readText()
        check(parser == expected) { "Rebuild $slug, the embedded parser is out of date." }
        File("build/tests/$slug-parser.js").writeText(parser)
        val screen = PreferenceScreen(app)
        screen.sharedPreferences = app.getSharedPreferences(source.getPreferenceKey(), 0)
        (source as ConfigurableSource).setupPreferenceScreen(screen)
        val prefs = screen.preferences.associateBy { it.key }
        check(prefs.size == screen.preferences.size && prefs.values.all {
            it.isVisible && it.title.isNotBlank() && it.summary.isNotBlank()
        })
        check(source.getFilterList().isNotEmpty())
        if (loader !is ChildFirstClassLoader2) return@use
        println("Testing ${source.name} from ${jar.name} as ${source.id}, ${prefs.size} settings.")
        when (slug) {
            "mangadistrictweb" -> district(source, prefs, factory)
            "mangadistrictmergeweb" -> district(source, prefs, factory)
            "toongodweb" -> toonGod(source, prefs, factory)
            "comixweb" -> comix(source, prefs, factory)
            else -> error("Unknown source $slug")
        }
        simulatedBrowser(source, slug)
        checkConcurrentSearch(source, "/${spec.getString("series")}/example/")
        checkShortChapterList(source)
        check(WebView.visited.size == WebView.destroyed)
        println("Passed $slug with all three loaders, WebView polling, errors, cancellation, recovery and cleanup.")
    }
}

fun main(args: Array<String>) = runBlocking {
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    val app = Application()
    Injekt.addSingleton(app)
    Injekt.addSingleton(NetworkHelper())
    val sites = JSONObject(File("sources/catalog.json").readText())
    for (slug in args) testSite(slug, sites.getJSONObject(slug), app)
}
