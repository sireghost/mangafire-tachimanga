package test.mangafireweb

import android.webkit.WebView
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.withTimeout
import test.sites.TestBrowser
import java.io.IOException

private const val prefix = "/title/ab12-night"
private const val original = "https://mfcdn.nl/images/poster/night.webp?mf_cover=1.6.13"
private const val icon = "https://s.mfcdn.nl/images/poster/night@100.webp"
private const val cdn = "https://k99.mfcdn1.xyz/mf/test-page-"

private fun document(main: String) = "<html><head><title>Night</title></head><body>$main</body></html>"

internal fun fireCatalog(page: Int) = document("""
    <section class="results">
        <a href="$prefix"><img data-src="$icon"><span class="manga-row__title">Night $page</span></a>
        <nav class="pagination"><button aria-current="page">$page</button><button>${page + 1}</button></nav>
    </section>
""")

internal fun fireSeriesPage(page: Int, count: Int, flag: String = "gb", language: String = "English"): String {
    val start = count - 20 * (page - 1)
    val next = if (start > 20) "<button aria-label='Next page'></button>" else ""
    val rows = (start downTo maxOf(1, start - 19)).joinToString("") { n ->
        val official = if (n % 2 == 0) "<span aria-label='Official'></span>" else ""
        """<div class="chapter"><a class="chapter__num" href="$prefix/chapter/x$n">
            <img class="flag" src="https://flagcdn.com/w40/$flag.png">
            <span class="chapter__label">Ch. $n</span>$official
            </a><span class="chapter__time">Yesterday</span></div>"""
    }
    return document("""
        <div class="hero"><img class="hero__img" src="$icon"><h1 class="hero__title">Night</h1>
            <span class="badge"><span class="badge__dot"></span>Releasing</span></div>
        <section class="chapters"><div class="chapters__toolbar">
            <button aria-label="Language: $language"><span class="dropdown__value">$language</span></button>
        </div><div class="chapters__list" aria-busy="false">$rows</div>
        <nav class="pagination"><button aria-current="page">$page</button>$next</nav></section>
    """)
}

internal fun fireReaderPage(images: List<Int>) = document("""
    <main class="reader">
        ${(1..5).joinToString("") { n -> """<button class="reader-progress__segment"
            aria-label="Page $n of 5" data-label="$n"></button>""" }}
        ${images.joinToString("") { n -> """<img class="reader-page__image" alt="Page $n" data-src="$cdn$n.webp">""" }}
    </main>
""")

internal suspend fun checkMangaFireBrowser(source: HttpSource) = withTimeout(12_000) {
    val before = WebView.visited.size
    TestBrowser().use { browser ->
        // The first browser frame still contains the previous catalog page.
        browser.route = { url, tick ->
            check(url.queryParameter("page") == "2" && url.queryParameter("languages") == "en")
            when (tick) {
                0 -> fireCatalog(1)
                2 -> fireCatalog(2)
                else -> null
            }
        }
        val popular = source.getPopularManga(2)
        val manga = popular.mangas.single()
        check(manga.title == "Night 2" && popular.hasNextPage) { "Read a stale catalog page: ${manga.title}" }
        check(manga.thumbnail_url == original && source.getMangaUrl(manga).endsWith(prefix))

        // Wrong-language initial rows, then three pages in the selected language.
        browser.raw = true
        browser.route = { url, tick ->
            check(url.encodedPath == prefix)
            when (tick) {
                0 -> fireSeriesPage(1, 44, "fr")
                2 -> fireSeriesPage(1, 43)
                3 -> fireSeriesPage(2, 43)
                4 -> fireSeriesPage(3, 43)
                else -> null
            }
        }
        val full = source.getMangaUpdate(manga, emptyList(), true, true)
        check(full.manga.title == "Night" && full.manga.status == SManga.ONGOING)
        check(full.manga.thumbnail_url == original && full.manga.url == manga.url)
        check(full.chapters.map { it.url } == (43 downTo 1).map { "$prefix/chapter/x$it" })
        check(full.chapters.take(2).map { it.scanlator } == listOf("unofficial", "official"))
        var frames = 0
        browser.raw = false
        browser.route = { _, tick ->
            frames++
            when (tick) {
                0 -> fireSeriesPage(1, 44)
                2 -> fireSeriesPage(2, 44)
                else -> null
            }
        }
        val updated = source.getMangaUpdate(manga, full.chapters, false, true)
        // The last row gets a new order marker. Unchanged rows before it
        // still reuse the previously checked objects.
        check(frames in 3..4 && updated.chapters[40] === full.chapters[39])
        check(updated.chapters.last().memo != full.chapters.last().memo)
        check(updated.chapters.map { it.url } == (44 downTo 1).map { "$prefix/chapter/x$it" })
        check(updated.chapters[1].date_upload == full.chapters.first().date_upload)
        val first = updated.chapters.first()
        browser.route = { url, tick ->
            check(url.encodedPath == first.url)
            when (tick) {
                0 -> fireReaderPage(listOf(3, 1, 2))
                2 -> fireReaderPage(listOf(5, 4, 3))
                else -> null
            }
        }
        val pages = source.getPageList(first)
        check(pages.map { it.imageUrl } == (1..5).map { "$cdn$it.webp" })
        check(pages.map { it.index } == (0..4).toList())
        browser.redirect = "https://mangafire.to$prefix/chapter/x1"
        try {
            source.getPageList(first)
            error("A different release was accepted")
        } catch (e: IOException) {
            check(e.message.orEmpty().contains("different chapter"))
        }
        check(WebView.imageLoading.drop(before) == listOf(false, false, false, true, true))
        check(WebView.visited.size == WebView.destroyed && browser.active == 0)
    }
}
