package eu.kanade.tachiyomi.extension.en.websource

import eu.kanade.tachiyomi.source.model.SChapter
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

internal fun chapterCount(payload: JSONObject): Int =
    payload.optJSONArray("chapterUrls")?.length() ?: payload.optJSONArray("chapters")?.length() ?: 0

// An incremental response includes only the prefix up to the join point.
// The caller still validates that join against the actual saved URLs.
private fun JSONObject.resultSize(saved: Int): Int {
    val count = chapterCount(this)
    val cut = optInt("resume")
    if (cut == 0) return count
    return if (cut in 20 until saved && cut <= 80 && count >= 20) count + saved - cut else -1
}

private inline fun JSONObject.releaseLinks(id: (String) -> String): Set<String> {
    val packed = optJSONArray("chapterUrls")
    val rows = if (packed == null) getJSONArray("chapters") else null
    val size = packed?.length() ?: requireNotNull(rows).length()
    val links = HashSet<String>(size)
    for (i in 0 until size) {
        val url = packed?.getString(i) ?: requireNotNull(rows).getJSONObject(i).getString("url")
        if (url.isBlank()) throw IOException("The chapter list contains a blank link. Please retry.")
        if (!links.add(id(url))) throw IOException("The website repeated a release. Refresh the list.")
    }
    return links
}

// Compare only the replaced prefix of an incremental response. A normal
// refresh leaves the older links in place and may prepend new releases.
// In that case the aligned suffix proves enough links survived without a set.
private inline fun JSONObject.missingAtLeast(history: List<SChapter>, limit: Int, id: (String) -> String): Boolean {
    val end = optInt("resume").takeIf { it > 0 } ?: history.size
    if (end < limit) return false
    val packed = optJSONArray("chapterUrls")
    val rows = if (packed == null) getJSONArray("chapters") else null
    val size = packed?.length() ?: requireNotNull(rows).length()
    if (end - size >= limit) return true
    var changed = maxOf(0, end - size)
    for (i in 0 until minOf(size, end)) {
        val index = size - i - 1
        val url = packed?.getString(index) ?: requireNotNull(rows).getJSONObject(index).getString("url")
        if (url != history[end - i - 1].url && ++changed >= limit) break
    }
    if (changed < limit) return false

    // A reordered list or a renamed slug can still contain every release.
    val links = releaseLinks(id)
    var missing = 0
    for (i in 0 until end) if (id(history[i].url) !in links && ++missing >= limit) return true
    return false
}

// New releases can conceal a temporary loss even when the total increases.
// Compare the saved links locally, once per edition. A second response must
// restore the saved releases or agree on the new set. Never send these IDs
// to the WebView, persist them, or use chapter numbers as identifiers.
internal inline fun confirmChapterChange(
    request: JSONObject,
    first: JSONObject,
    history: List<SChapter>,
    id: (String) -> String,
    readAgain: () -> JSONObject,
): JSONObject {
    val saved = history.size
    if (saved < 2 || request.optBoolean("mergeDuplicates") || request.optBoolean("preferVolumes")) return first
    val count = first.resultSize(saved)
    if (count < 1 || !first.missingAtLeast(history, (saved + 4) / 5, id)) return first
    val second = readAgain()
    val confirmed = second.resultSize(saved)
    if (confirmed >= saved && !second.missingAtLeast(history, 1, id)) return second
    if (confirmed != count || second.optInt("resume") != first.optInt("resume") ||
        second.releaseLinks(id) != first.releaseLinks(id))
        throw IOException("The website returned different chapter lists. Please retry.")
    return second
}

// Only the first 80 links fit in the incremental WebView request. A release
// from further down can move to the front and get a new slug at the same
// time. Check its stable release ID before reusing the rest of the history.
internal inline fun overlapsHistory(
    payload: JSONObject,
    previous: JSONArray,
    history: List<SChapter>,
    cut: Int,
    id: (String) -> String,
): Boolean {
    val packed = payload.optJSONArray("chapterUrls")
    val rows = if (packed == null) payload.getJSONArray("chapters") else null
    val size = packed?.length() ?: requireNotNull(rows).length()
    // The usual case is the exact prefix we just sent to the site reader.
    // No need to allocate a set or walk thousands of saved rows again.
    if (size == cut && (0 until size).all { index ->
        val url = packed?.getString(index) ?: requireNotNull(rows).getJSONObject(index).getString("url")
        previous.optString(index) == url
    }) return false

    val fresh = HashSet<String>(size)
    for (index in 0 until size) {
        val url = packed?.getString(index) ?: requireNotNull(rows).getJSONObject(index).getString("url")
        fresh.add(id(url))
    }
    for (index in cut until history.size) if (id(history[index].url) in fresh) return true
    return false
}
