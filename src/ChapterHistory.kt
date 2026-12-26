package eu.kanade.tachiyomi.extension.all.mangafireweb

import eu.kanade.tachiyomi.source.model.SChapter
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val HISTORY = "mangafireweb.history"
private const val RESCAN_AFTER = 24 * 60 * 60 * 1000L

// The host saves chapter memos with the library. One small marker on the last
// row identifies a complete list, without caching titles or expiring page URLs.
// Catalog searches can replace manga-level memos, so keep it on a chapter.
private fun List<SChapter>.stamp(edition: Edition): String {
    val order = fold(1) { hash, chapter -> 31 * hash + chapter.url.hashCode() }
    return "${edition.code}:$size:$order"
}

internal fun List<SChapter>.checkedAt(edition: Edition, path: String, now: Long, selection: String = ""): Long? {
    if (size <= 20) return null
    val marker = (last().memo[HISTORY] as? JsonPrimitive)?.content ?: return null
    val checked = marker.substringBefore(':').toLongOrNull() ?: return null
    if (now - checked !in 0 until RESCAN_AFTER || marker.substringAfter(':') != stamp(edition) + selection) return null
    return checked.takeIf { all { validChapter(it.url, path) } }
}

internal fun List<SChapter>.markComplete(edition: Edition, checked: Long, selection: String = ""): List<SChapter> {
    if (size <= 20) return this
    val value = JsonPrimitive("$checked:" + stamp(edition) + selection)
    val tail = last()
    if (tail.memo[HISTORY] == value) return this
    // The host can keep the objects from the old list. Never modify those.
    val copy = SChapter.create().apply {
        url = tail.url
        name = tail.name
        chapter_number = tail.chapter_number
        date_upload = tail.date_upload
        scanlator = tail.scanlator
        memo = JsonObject(tail.memo + (HISTORY to value))
    }
    return dropLast(1) + copy
}
