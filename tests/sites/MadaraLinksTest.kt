package test.sites

import androidx.preference.Preference
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.HttpUrl

internal suspend fun checkMadaraLinks(
    source: HttpSource, prefs: Map<String, Preference>, home: String, archive: String,
    count: () -> Int, current: () -> HttpUrl,
) {
    val alternate = if (archive == "series") "https://www.mangadistrict.com" else "https://toongod.org"
    val search = "$alternate/page/6/?post_type=wp-manga&s=Snow+%26+Wind&genre%5B%5D=adventure" +
        "&genre%5B1%5D=action&op=1&adult=1&status%5B%5D=end&release=2022&author=A%2BB&artist=Water" +
        "&m_orderby=rating&utm_campaign=ignore#skip"
    val stored = prefs.getValue("rating").currentValue as String
    prefs.change("rating", "0")
    val result = source.getSearchManga(2, search, FilterList())
    check(result.mangas.isNotEmpty())
    val url = current()
    check(url.encodedPath == "/page/2/" && url.toString().startsWith("$home/") && url.fragment == null)
    check(url.queryParameter("s") == "Snow & Wind" && url.queryParameter("post_type") == "wp-manga")
    check(url.queryParameter("author") == "A+B" && url.queryParameter("artist") == "Water")
    check(url.queryParameter("adult") == "1" && url.queryParameter("m_orderby") == "rating")
    check(url.queryParameter("release") == "2022" && url.queryParameter("status[]") == "end")
    check(url.queryParameterValues("genre[]") == listOf("action", "adventure") && url.queryParameter("op") == "1")
    check(url.queryParameter("utm_campaign") == null)
    source.getSearchManga(1, "$home/?s=A+Title", FilterList())
    check(current().queryParameter("adult") == "0" && prefs.getValue("rating").currentValue == "0")
    prefs.change("rating", stored)
    source.getSearchManga(1, "$home/$archive/page/4/?m_orderby=modified", FilterList())
    check(current().toString() == "$home/$archive/?m_orderby=modified")
    val before = count()
    for (link in listOf("https://example.invalid/?s=other", "$home/?unrelated=only",
        "$home/?s=title&post_type=post", "$home/unrelated/../?s=title", "$home:9000/?s=title",
        "http://example.invalid/?s=title", "$home/dashboard/?s=test")) {
        check(source.getSearchManga(1, link, FilterList()).mangas.isEmpty())
    }
    for (pair in listOf("adult=5", "genre[]=not-a-genre", "status[]=invalid", "op=3", "m_orderby=typo",
        "author=A&author=B")) {
        rejects("filter") { source.getSearchManga(1, "$home/?s=River&$pair", FilterList()) }
    }
    rejects("Release year") { source.getSearchManga(1, "$home/?s=River&release=invalid", FilterList()) }
    check(count() == before)
    println("Passed pasted catalog searches, filters, page selection, ratings and unrelated link rejection.")
}
