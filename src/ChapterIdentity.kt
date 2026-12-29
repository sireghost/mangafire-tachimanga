package eu.kanade.tachiyomi.extension.all.mangafireweb

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// A title's human-readable slug can change. Tachimanga keeps progress by
// the stored URL, so keep that URL and use the newer address for navigation.
// Only follow the same series ID and (for a reader) the same release ID.
private const val LIVE_PATH = "mangafireweb.currentPath"
private const val EDITION_PATH = "mangafireweb.editionPath"
private const val LIVE_EDITIONS = "mangafireweb.currentEditions"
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

// Two editions may share a title ID. A changed slug must never claim a
// sibling's address, even when both redirects carry that same ID.
internal fun independentEditions(previous: List<String>, current: List<String>): Boolean {
    if (previous == current) return true
    val known = previous.toHashSet()
    return current.size == previous.size && current.toSet().size == current.size &&
        current.indices.all { current[it] == previous[it] || current[it] !in known }
}

internal fun SManga.liveEditions(paths: List<String>): List<String> {
    val saved = memo[LIVE_EDITIONS] as? JsonObject ?: return paths
    val live = paths.map { path ->
        val next = (saved[path] as? JsonPrimitive)?.content ?: return@map path
        if (seriesPath(next) != next || next.substringBefore('-') != path.substringBefore('-')) return paths
        next
    }
    return if (independentEditions(paths, live)) live else paths
}

internal fun SManga.retainEditions(saved: SManga, paths: List<String>, live: List<String>) {
    val changes = paths.indices.filter { live[it] != paths[it] }.associate { paths[it] to JsonPrimitive(live[it]) }
    val previous = saved.memo - LIVE_EDITIONS
    memo = if (changes.isEmpty()) JsonObject(previous) else JsonObject(previous + (LIVE_EDITIONS to JsonObject(changes)))
}

internal fun SChapter.liveChapterPath(): String {
    val live = (memo[LIVE_PATH] as? JsonPrimitive)?.content ?: return url
    return if (validChapter(live, url.substringBefore("/chapter/")) && live.releaseId() == url.releaseId()) live else url
}

// A release added after a rename has the newer slug in its saved URL. Keep
// its original edition too, since two editions can share both IDs.
internal fun SChapter.rememberEdition(edition: String) {
    if (!url.startsWith("$edition/chapter/"))
        memo = JsonObject(memo + (EDITION_PATH to JsonPrimitive(edition)))
}

internal fun editionHistory(paths: List<String>, history: List<SChapter>): Map<String, List<SChapter>> {
    val result = paths.associateWith { mutableListOf<SChapter>() }
    if (history.isEmpty()) return result
    val byId = paths.groupBy { it.substringBefore('-') }
    val aliases = mutableMapOf<String, String?>()
    val unknown = mutableListOf<SChapter>()
    for (row in history) {
        val parent = row.url.substringBefore("/chapter/")
        val choices = byId[parent.substringBefore('-')] ?: continue
        val owner = when {
            parent in result -> parent
            choices.size == 1 -> choices.single()
            else -> (row.memo[EDITION_PATH] as? JsonPrimitive)?.content?.takeIf { it in choices }
        }
        if (owner == null) {
            unknown.add(row)
            continue
        }
        result.getValue(owner).add(row)
        // An older version only recorded the live link on pre-rename rows.
        // Use it as evidence for siblings only when the mapping is unique.
        if (choices.size > 1 && LIVE_PATH in row.memo) {
            val live = row.liveChapterPath().substringBefore("/chapter/")
            if (live !in result) aliases[live] = if (live !in aliases || aliases[live] == owner) owner else null
        }
    }
    for (row in unknown) {
        val owner = aliases[row.url.substringBefore("/chapter/")] ?: continue
        result.getValue(owner).add(row)
    }
    return result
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
