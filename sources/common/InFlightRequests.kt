package eu.kanade.tachiyomi.extension.en.websource

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/**
 * The host may ask for the same catalog, title, or chapter twice together.
 * Share a running read in one source. Each caller maps its own output from
 * the read-only response. Completed reads and failures leave no cache entry.
 */
internal class InFlightRequests {
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject?>>()

    suspend fun read(url: String, options: JSONObject, webView: Boolean = true,
                     load: suspend () -> JSONObject): JSONObject {
        // Snapshot the options before a WebView attaches its session fields.
        val key = "$webView $url $options"
        val owner = CompletableDeferred<JSONObject?>()
        while (true) {
            coroutineContext.ensureActive()
            val other = pending.putIfAbsent(key, owner) ?: break
            other.await()?.let { return it }
            // The first caller was cancelled. A remaining caller may retry.
        }
        try {
            val result = try {
                load()
            } finally {
                // A resumed caller can immediately request a fresh copy.
                // Remove the entry before any waiter is resumed.
                pending.remove(key, owner)
            }
            owner.complete(result)
            return result
        } catch (e: CancellationException) {
            owner.complete(null)
            throw e
        } catch (e: Throwable) {
            owner.completeExceptionally(e)
            throw e
        }
    }
}
