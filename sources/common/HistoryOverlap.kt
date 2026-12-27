package eu.kanade.tachiyomi.extension.en.websource

import eu.kanade.tachiyomi.source.model.SChapter
import org.json.JSONArray
import org.json.JSONObject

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
