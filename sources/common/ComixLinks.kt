package eu.kanade.tachiyomi.extension.en.websource

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException

// Comix can rename both the title slug and the text after a numeric release
// ID. Keep the old URL as the library key and the verified link for reading.
// Neither chapter numbers nor translated names are stable release IDs.
private const val COMIX_PATH = "comixweb.currentPath"
private val titleId = Regex("""/title/([a-zA-Z0-9]+)(?:-[^/?#]+)?""")

internal fun sameTitle(expected: String, actual: String?): Boolean {
    if (expected == actual) return true
    if (!IS_COMIX || actual == null) return false
    val id = titleId.matchEntire(expected)?.groupValues?.get(1) ?: return false
    return titleId.matchEntire(actual)?.groupValues?.get(1) == id
}

internal fun SManga.currentTitle(path: String): String {
    if (!IS_COMIX) return path
    val live = (memo[COMIX_PATH] as? JsonPrimitive)?.content ?: return path
    return if (titlePath(live) == live && sameTitle(path, live)) live else path
}

internal fun SManga.retainComixTitle(saved: SManga, path: String) {
    val live = url
    url = saved.url
    val previous = saved.memo - COMIX_PATH
    memo = if (live == path) JsonObject(previous) else JsonObject(previous + (COMIX_PATH to JsonPrimitive(live)))
}

internal fun String.comixId(): String? {
    val start = lastIndexOf('/') + 1
    var before = start
    while (before < length && this[before] in '0'..'9') before++
    if (before == start || before < length && (before == lastIndex || this[before] != '-')) return null
    return substring(start, before)
}

internal fun SChapter.currentChapter(): String {
    if (!IS_COMIX) return url
    val live = (memo[COMIX_PATH] as? JsonPrimitive)?.content ?: return url
    val id = url.comixId() ?: return url
    return if (chapterPath(live) == live && live.comixId() == id &&
        sameTitle(url.substringBeforeLast('/'), live.substringBeforeLast('/'))) live else url
}

internal class ComixLinks(parent: String, private val history: List<SChapter>) {
    private val issued = hashSetOf<String>()
    private var position = 0

    // On the common unchanged-page refresh only the newest 20 records
    // need checking. Index the library once if anything actually moved.
    private val saved by lazy(LazyThreadSafetyMode.NONE) {
        val known = hashMapOf<String, String?>()
        for (row in history) {
            val url = row.url
            if (chapterPath(url, parent) == null &&
                (chapterPath(url) != url || !sameTitle(parent, url.substringBeforeLast('/')))) continue
            val key = url.comixId() ?: continue
            known[key] = if (key in known) null else url
        }
        known
    }

    fun preserve(chapter: SChapter) {
        val live = chapter.url
        val previousRow = history.getOrNull(position++)
        val id = live.comixId() ?: return
        if (!issued.add(id)) throw IOException("Comix repeated a release under two addresses. Refresh the list.")
        if (history.isEmpty() || previousRow?.url == live) return
        val previous = saved[id] ?: return
        if (previous == live) return
        chapter.url = previous
        chapter.memo = JsonObject(chapter.memo + (COMIX_PATH to JsonPrimitive(live)))
    }
}
