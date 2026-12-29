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

private fun JSONObject.releaseLinks(): Set<String> {
    val packed = optJSONArray("chapterUrls")
    val rows = if (packed == null) getJSONArray("chapters") else null
    val links = hashSetOf<String>()
    for (i in 0 until chapterCount(this)) {
        val url = packed?.getString(i) ?: requireNotNull(rows).getJSONObject(i).getString("url")
        if (url.isBlank() || !links.add(url)) throw IOException("The chapter list is inconsistent. Please retry.")
    }
    return links
}

// A transient but apparently complete list can make the host delete saved
// releases. Recheck a drop of 20% or more once, per edition. Empty results,
// access failures and intentional display filters keep their existing handling.
internal inline fun confirmChapterDrop(request: JSONObject, first: JSONObject, readAgain: () -> JSONObject): JSONObject {
    val saved = request.optInt("savedCount")
    if (saved < 2 || request.optBoolean("mergeDuplicates") || request.optBoolean("preferVolumes")) return first
    val count = first.resultSize(saved)
    if (count < 1 || count * 5L > saved * 4L) return first
    val second = readAgain()
    val confirmed = second.resultSize(saved)
    if (confirmed >= saved) return second
    if (confirmed != count || second.optInt("resume") != first.optInt("resume") ||
        second.releaseLinks() != first.releaseLinks())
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
