package test.sites

import androidx.preference.Preference
import eu.kanade.tachiyomi.network.TransportFixture
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject

/** Exercise both packages with identical cards. Only Merge may fetch candidate details. */
internal suspend fun districtEditions(source: HttpSource, prefs: Map<String, Preference>, merge: Boolean) {
    val original = TransportFixture.reply
    val requests = mutableListOf<String>()
    val series = fixture("district", "series")
    val base = "river" to "The River"
    val uncensored = "river-uncensored" to "The River (Uncensored)"
    val official = "river-official" to "The River (Official)"
    val other = "another" to "Other"
    val entries = listOf(uncensored, other, official, base)
    var cards = entries
    var modify: (String, String) -> String = { _, html -> html }
    val mergedUrl = "merged:/series/river/|/series/river-official/|/series/river-uncensored/"
    fun catalog() = cards.joinToString("") { (slug, name) ->
        "<div class='page-item-detail'><div class='post-title'><a href='/series/$slug/'>$name</a></div></div>"
    }
    fun details(path: String): String {
        val slug = path.removePrefix("/series/").trimEnd('/')
        val name = cards.single { it.first == slug }.second
        val html = series.replace("/series/river/", path).replace("The River", name)
        return modify(slug, html)
    }
    TransportFixture.reply = { incoming ->
        check(incoming.method == "GET" && incoming.url.host == "mangadistrict.com")
        val path = incoming.url.encodedPath
        requests.add(path)
        val result = if (path == "/series/" || path == "/") catalog() else details(path)
        Response.Builder().request(incoming).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(result.toResponseBody()).build()
    }
    suspend fun separated() {
        val titles = source.getLatestUpdates(1).mangas
        check(titles.map { it.url } == cards.map { "/series/${it.first}/" }) { "Unmerged titles changed site order" }
    }
    suspend fun joined() = source.getPopularManga(1).mangas.single { it.url.startsWith("merged:") }
    try {
        separated()
        check(requests == listOf("/series/"))
        if (!merge) {
            check("merge_titles" !in prefs)
            return
        }
        checkPreviewLimits(source)
        prefs.change("merge_titles", true)
        val results = source.getSearchManga(1, "The River", FilterList())
        val title = results.mangas.first()
        check(results.mangas.map { it.title } == listOf("The River", "Other"))
        check(title.url == mergedUrl && title.initialized && title.author == "Writer A")
        check(requests.size == 5 && "/series/another/" !in requests)
        cards = entries.reversed()
        check(joined().url == mergedUrl) { "Reordering cards changed the library identity" }
        val verified = requests.size
        val update = source.getMangaUpdate(title, emptyList(), true, true)
        check(requests.size == verified) { "The first open downloaded the same three edition pages twice" }
        val chapters = update.chapters
        check(chapters.size == 12 && chapters.distinctBy { it.url }.size == 12)
        for (edition in listOf("Official", "Uncensored", "Unlabeled")) {
            check(chapters.count { it.scanlator == edition } == 3)
            check(chapters.single { it.scanlator == "$edition · Example Scans" }.chapter_number == 9f)
        }
        check(chapters.take(3).all { it.chapter_number == 9.5f })
        val secondOpen = source.getMangaUpdate(title, emptyList(), false, true)
        check(requests.size == verified + 3 && secondOpen.chapters.map { it.url } == chapters.map { it.url })
        joined()
        val refreshing = requests.size
        val savedUpdate = source.getMangaUpdate(title, chapters, false, true)
        check(requests.size == refreshing + 3 && savedUpdate.chapters.map { it.url } == chapters.map { it.url })
        // One missing release out of twelve is a 25% drop for this edition.
        // Only the affected edition should be loaded a second time.
        var partial = true
        modify = { slug, html ->
            if (partial && slug == official.first) {
                partial = false
                html.replaceFirst("class=\"mtp-ch\"", "class=\"loading\"")
                    .replace("class=\"mtp-count\">4", "class=\"mtp-count\">3")
            } else html
        }
        val beforeDrop = requests.size
        val recovered = source.getMangaUpdate(title, chapters, true, true)
        check(recovered.chapters.map { it.url } == chapters.map { it.url })
        val calls = requests.drop(beforeDrop)
        check(calls.size == 4 && calls.count { it == "/series/river-official/" } == 2)
        // A new release replaces an older one in just one edition, with no change to the count.
        partial = true
        modify = { slug, html ->
            if (partial && slug == uncensored.first) {
                partial = false
                html.replace("chapter-9-alt/", "chapter-9-new/")
            } else html
        }
        val beforeSwap = requests.size
        val restored = source.getMangaUpdate(title, chapters, false, true)
        check(restored.chapters.map { it.url } == chapters.map { it.url })
        val rechecked = requests.drop(beforeSwap)
        check(rechecked.size == 4 && rechecked.count { it == "/series/river-uncensored/" } == 2)
        modify = { _, html -> html }
        joined()
        prefs.change("full_covers", false)
        val changedOption = requests.size
        source.getMangaUpdate(title, emptyList(), true, true)
        check(requests.size == changedOption + 3)
        prefs.change("full_covers", true)
        val earlier = SManga.create().apply {
            url = "merged:/series/river-uncensored/|/series/river/|/series/river-official/"
            this.title = "The River"
        }
        val legacy = source.getMangaUpdate(earlier, chapters, true, true)
        check(legacy.manga.url == earlier.url && legacy.chapters.map { it.url } == chapters.map { it.url })
        check(source.getMangaUrl(earlier) == "https://mangadistrict.com/series/river-uncensored/")
        check(source.getMangaUpdate(title, chapters, true, false).chapters === chapters)
        check(source.getMangaUpdate(title, chapters, false, true).manga === title)

        // Keep the selected artwork if an edition still publishes it, but
        // update its query and let a new poster replace a retired one.
        val poster = "https://cdn.mangadistrict.com/thumbnail/river.webp"
        check(title.thumbnail_url == poster)
        modify = { slug, html ->
            html.replace("river.webp", if (slug == official.first) "river.webp?revision=2" else "new.webp")
        }
        val revised = source.getMangaUpdate(title, chapters, true, false)
        check(revised.manga.thumbnail_url == "$poster?revision=2" && revised.chapters === chapters)
        modify = { _, html -> html.replace("river.webp", "new.webp") }
        val changed = source.getMangaUpdate(revised.manga, chapters, true, true)
        check(changed.manga.thumbnail_url == poster.replace("river.webp", "new.webp"))
        check(changed.chapters.map { it.url } == chapters.map { it.url })
        modify = { _, html -> html.replace("og:image", "missing") }
        val withoutArt = source.getMangaUpdate(changed.manga, chapters, true, false)
        check(withoutArt.manga.thumbnail_url == changed.manga.thumbnail_url && title.thumbnail_url == poster)
        modify = { slug, html ->
            val extra = if (slug == uncensored.first) " · 강" else ""
            html.replace("</h1>", "</h1><div class='mtp-alt'><p class='mtp-clamp-body'>The River · River, Run$extra</p></div>")
        }
        val originalDescription = joined()
        check(originalDescription.description == title.description)
        prefs.change("show_aliases", true)
        val preview = source.getMangaUpdate(originalDescription, emptyList(), true, true)
        val extended = title.description + "\n\nAlternative titles\nRiver, Run\n강"
        check(preview.manga.description == extended && preview.chapters.size == 12)
        check(joined().description == extended)
        prefs.change("show_aliases", false)
        check(source.getMangaUpdate(title, emptyList(), true, true).manga.description == title.description)

        modify = { slug, html -> if (slug == uncensored.first)
            html.substringBefore("<div id=\"mtp-chapters\"") +
                "<div id='mtp-chapters'><span class='mtp-count'>0</span>No chapters</div></body></html>"
            else html }
        rejects("no releases") { source.getMangaUpdate(title, chapters, false, true) }
        check(source.getMangaUpdate(title, emptyList(), true, true).chapters.size == 8)
        modify = { slug, html -> if (slug == official.first)
            html.replace("class=\"mtp-count\">4", "class=\"mtp-count\">9") else html }
        separated()
        rejects("incomplete") { source.getMangaUpdate(title, chapters, true, true) }
        modify = { _, html -> html.replace("2024-02-29", "7 hours ago") }
        val unchanged = source.getMangaUpdate(title, chapters, false, true)
        check(unchanged.chapters.map { it.date_upload } == chapters.map { it.date_upload })
        modify = { slug, html -> if (slug == official.first) html.replace("Writer A", "Other Writer") else html }
        rejects("credits") { source.getMangaUpdate(title, chapters, true, true) }
        separated()
        modify = { slug, html -> if (slug == official.first) html.replace("Painter B", "Painter D") else html }
        separated()
        modify = { slug, html -> if (slug == official.first) html.replace("Writer A", "Writer A (Official)") else html }
        separated()
        modify = { slug, html -> if (slug == official.first) html.replace("The River", "Another River") else html }
        separated()
        for (missing in listOf("", "Unknown", "N/A", "—")) {
            modify = { _, html -> html.replace("Writer A", missing) }
            separated()
        }
        modify = { slug, html -> if (slug == base.first) html.replace("Painter B", "").replace("Artist C", "")
            .replace(" &amp; ", "") else html }
        check(joined().url == mergedUrl)
        modify = { slug, html -> if (slug == base.first) "<html><title>Just a moment...</title></html>" else html }
        separated()
        modify = { _, html -> html }
        cards = entries + listOf("year" to "The River (1994)", "release" to "The River (Official Release)",
            "unknown" to "The River (Official 다른)", "punctuation" to "The River!")
        val untouched = source.getLatestUpdates(1).mangas.map { it.url }
        check(untouched == listOf(mergedUrl, "/series/another/", "/series/year/", "/series/release/",
            "/series/unknown/", "/series/punctuation/"))
        cards = listOf("fantasy" to "Fantasy", "fantasy-official" to "Fantasy (Official Uncensored)",
            "fantasy-fan" to "Fantasy (Uncensored Fan Edition)")
        val combined = source.getMangaUpdate(joined(), emptyList(), true, true)
        val labels = combined.chapters.filter { it.chapter_number == 0f }.map { it.scanlator }.toSet()
        check(labels == setOf("Unlabeled", "Official · Uncensored", "Fan · Uncensored"))
        cards = listOf("a" to "The Fan", "b" to "The Fan", "c" to "The Fan (Official)")
        val duplicates = source.getMangaUpdate(joined(), emptyList(), true, true).chapters
        check(duplicates.filter { it.chapter_number == 0f }.map { it.scanlator }.distinct().size == 3)
        val invalid = SManga.create().apply { url = mergedUrl + "|/not-a-series/" }
        val before = requests.size
        rejects("Invalid") { source.getMangaUpdate(invalid, chapters, true, true) }
        check(requests.size == before)
        println("Passed stable and legacy merged links, strict credits, site order, separate labels and incomplete editions.")
    } finally {
        if (merge) prefs.change("merge_titles", false)
        TransportFixture.reply = original
    }
}

// Use a virtual clock for expiry and eviction checks on the signed class.
private fun checkPreviewLimits(source: HttpSource) {
    val type = requireNotNull(source.javaClass.classLoader).loadClass(source.javaClass.packageName + ".EditionPreview")
    var now = 0L
    val clock = { now }
    val previews = type.getConstructor(Function0::class.java).newInstance(clock)
    val flag = Boolean::class.javaPrimitiveType
    val remember = type.getMethod("remember", String::class.java, flag, flag, Map::class.java)
    val take = type.getMethod("take", String::class.java, List::class.java, flag, flag, flag)
    val paths = listOf("two", "one")
    fun store(key: String, size: Int, webView: Boolean = false) {
        val value = listOf("one", "two").associateWith { path ->
            JSONObject().put("chapterUrls", JSONArray(List(size) { path }))
        }
        remember.invoke(previews, key, true, webView, value)
    }
    fun read(key: String, webView: Boolean = false) =
        take.invoke(previews, key, paths, true, webView, true) as List<*>?
    for (mode in listOf(false, true)) {
        store("changed-mode", 3, mode)
        check(read("changed-mode", !mode) == null && read("changed-mode", mode) == null)
    }
    store("before", 1)
    now += 29_000_000_000
    check((read("before")!!.first() as JSONObject).getJSONArray("chapterUrls").getString(0) == "two")
    check(read("before") == null)
    store("expired", 1)
    now += 30_000_000_000
    check(read("expired") == null)
    for (n in 0..6) store("title-$n", 1)
    check(read("title-0") == null && read("title-1") != null)
    store("large", 1250)
    check(read("title-6") == null)
    store("tooLarge", 1251)
    check(read("tooLarge") == null && read("large") != null)
    store("empty", 0)
    check(read("empty") == null)
}
