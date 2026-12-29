package eu.kanade.tachiyomi.extension.en.websource

import org.json.JSONObject

/**
 * MangaDistrict can provide every chapter while checking the credits for
 * a possible merge. Hold just the parsed rows for a brief first
 * open. Never retain a document, reader URLs, or the user's chapter objects.
 */
internal class EditionPreview(private val clock: () -> Long = System::nanoTime) {
    companion object {
        const val MAX_CHAPTERS = 2500
    }

    private data class Entry(
        val at: Long, val fullCovers: Boolean, val webView: Boolean, val pages: Map<String, JSONObject>, val size: Int,
    )

    private val entries = linkedMapOf<String, Entry>()

    private fun prune(now: Long) {
        val iterator = entries.values.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().at !in 0L until 30_000_000_000L) iterator.remove()
        }
    }

    @Synchronized
    fun remember(address: String, fullCovers: Boolean, webView: Boolean, pages: Map<String, JSONObject>) {
        entries.remove(address)
        val now = clock()
        prune(now)
        var size = 0
        for (page in pages.values) {
            val count = page.optJSONArray("chapterUrls")?.length() ?: return
            if (count == 0) return
            size += count
            if (size > MAX_CHAPTERS) return
        }
        entries[address] = Entry(now, fullCovers, webView, pages, size)
        while (entries.size > 6 || entries.values.sumOf { it.size } > MAX_CHAPTERS) {
            entries.remove(entries.keys.first())
        }
    }

    @Synchronized
    fun take(address: String, paths: List<String>, fullCovers: Boolean, webView: Boolean,
             firstOpen: Boolean): List<JSONObject>? {
        prune(clock())
        val ready = entries.remove(address) ?: return null
        if (!firstOpen || ready.fullCovers != fullCovers || ready.webView != webView ||
            ready.pages.size != paths.size) return null
        // The catalog can be in a different order than the stable library URL.
        return paths.map { ready.pages[it] ?: return null }
    }

    @Synchronized
    fun forget(address: String) {
        entries.remove(address)
    }
}
