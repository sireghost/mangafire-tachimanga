package eu.kanade.tachiyomi.extension.all.mangafireweb

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// A title's human-readable slug can change. Tachimanga keeps progress by
// the stored URL, so keep that URL and use the newer address for navigation.
// Only follow the same series ID and (for a reader) the same release ID.
private const val LIVE_PATH = "mangafireweb.currentPath"
internal fun String.releaseId() = trimEnd('/').substringAfterLast('/')

internal fun SManga.liveSeriesPath(saved: String): String {
    val live = (memo[LIVE_PATH] as? JsonPrimitive)?.content ?: return saved
    return if (seriesPath(live) == live && live.substringBefore('-') == saved.substringBefore('-')) live else saved
}

internal fun SManga.retainIdentity(saved: SManga, path: String) {
    val current = seriesPath(url)
    url = saved.url
    val previous = saved.memo - LIVE_PATH
    memo = if (current != null && current != path) JsonObject(previous + (LIVE_PATH to JsonPrimitive(current)))
        else JsonObject(previous)
}

internal fun SChapter.liveChapterPath(): String {
    val live = (memo[LIVE_PATH] as? JsonPrimitive)?.content ?: return url
    return if (validChapter(live, url.substringBefore("/chapter/")) && live.releaseId() == url.releaseId()) live else url
}

internal class ChapterIdentity(private val parent: String, private val history: List<SChapter>) {
    private val prefix = "$parent/chapter/"
    private val originalSlug = history.all { it.url.startsWith(prefix) && !it.url.endsWith('/') }
    // A normal update with unchanged links does not need an ID index.
    private val saved by lazy(LazyThreadSafetyMode.NONE) {
        val known = hashMapOf<String, String?>()
        for (row in history) {
            if (!validChapter(row.url, parent)) continue
            val key = row.url.releaseId()
            // Never guess between two different saved addresses for one ID.
            known[key] = if (key in known) null else row.url
        }
        known
    }

    fun preserve(chapter: SChapter) {
        val live = chapter.url
        if (history.isEmpty() || originalSlug && live.startsWith(prefix) && !live.endsWith('/')) return
        val before = saved[live.releaseId()] ?: return
        if (before == live) return
        chapter.url = before
        chapter.memo = JsonObject(chapter.memo + (LIVE_PATH to JsonPrimitive(live)))
    }
}
