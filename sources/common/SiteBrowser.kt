package eu.kanade.tachiyomi.extension.en.websource

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal fun interface Browser {
    suspend fun read(url: String, options: JSONObject): JSONObject
}

/**
 * Keep the site's JavaScript inside the host WebView. The extension asks for
 * rendered metadata and image links only. It never needs a login or API key.
 */
internal object SiteBrowser : Browser {
    // Limit competing WebViews during migration. A reader can still open
    // while a long title is collecting its chapter list.
    private val browsing = Semaphore(2)
    private val reading = Semaphore(1)

    override suspend fun read(url: String, options: JSONObject): JSONObject {
        val origin = ORIGINS.singleOrNull { url.startsWith("$it/") }
            ?: throw IOException("Unrecognized $DISPLAY host.")
        val path = url.removePrefix(origin).substringBefore('?')
        // Keep the caller's request unchanged so simultaneous confirmations
        // can share the next load even if only one caller opened this page.
        val session = JSONObject()
        for (key in options.keys()) session.put(key, options.get(key))
        session.put("origins", org.json.JSONArray(ORIGINS)).put("path", path).put("series", SERIES)
        val gate = if (options.getString("action") == "reader") reading else browsing
        return gate.withPermit { open(url, session) }
    }

    private suspend fun open(url: String, options: JSONObject): JSONObject {
        val session = Session()
        return try {
            session.load(url, options.getString("action") == "reader")
            session.poll(options)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("$DISPLAY could not load the site. ${e.message.orEmpty()}", e)
        } finally {
            session.close()
        }
    }

    private class Session {
        private val main = Handler(Looper.getMainLooper())
        private var view: WebView? = null

        suspend fun load(url: String, loadImages: Boolean) {
            withTimeoutOrNull(12_000) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    main.post {
                        if (!continuation.isActive) return@post
                        try {
                            val web = WebView(Injekt.get<Application>())
                            view = web
                            web.settings.javaScriptEnabled = true
                            web.settings.domStorageEnabled = true
                            // Metadata pages only need image attributes. Do
                            // not download their thumbnails. Reader pages keep
                            // image loading enabled for lazy-image scripts.
                            web.settings.loadsImagesAutomatically = loadImages
                            web.settings.allowFileAccess = false
                            web.settings.allowContentAccess = false
                            // Leave resource loading to WebKit. Tachimanga checks which
                            // methods are overridden on the concrete client subclass.
                            web.webViewClient = object : WebViewClient() {}
                            web.loadUrl(url)
                            continuation.resume(Unit)
                        } catch (e: Exception) {
                            continuation.resumeWithException(e)
                        }
                    }
                }
            } ?: throw IOException("Tachimanga could not start a WebView. Update the app and try again.")
        }

        private suspend fun evaluate(script: String): String? =
            suspendCancellableCoroutine { continuation ->
                main.post {
                    if (!continuation.isActive) return@post
                    try {
                        val web = view ?: throw IOException("$DISPLAY WebView closed.")
                        web.evaluateJavascript(script) { result ->
                            if (continuation.isActive) continuation.resume(result)
                        }
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }
                }
            }

        suspend fun poll(options: JSONObject): JSONObject {
            // Install after navigation. Calling a small function on subsequent ticks
            // avoids sending the parser repeatedly across the Java/WebKit boundary.
            val install = runningScript(options)
            var installed = false
            var stage = "opening the page"
            val started = System.nanoTime()
            var advanced = started
            delay(INITIAL_DELAY)
            while (true) {
                val now = System.nanoTime()
                if (now - advanced > 22_000_000_000L || now - started > 300_000_000_000L) {
                    val hint = if (IS_COMIX) "Try another domain in source settings." else "Open the site in WebView and try again."
                    throw IOException("$DISPLAY timed out while loading $stage. $hint")
                }
                val result = withTimeoutOrNull(8_000) {
                    if (installed) evaluate(NEXT_STEP)
                    else if (evaluate(READY)?.contains("ready") == true) evaluate(install)
                    else null
                }
                val data = readResult(result)
                installed = data != null
                when (data?.optString("state")) {
                    "done" -> return data
                    "error" -> throw IOException("$DISPLAY: ${data.optString("message")}")
                    "wait" -> {
                        val current = data.optString("progress", stage)
                        if (stage != current) {
                            stage = current
                            advanced = now
                        }
                    }
                }
                // Short polls while advancing the reader and chapter lists.
                // A slow site backs off without creating another WebView.
                delay(pollDelay(data?.optInt("retryMs", 100) ?: 100, (now - advanced) / 1_000_000L))
            }
        }

        fun close() {
            main.post {
                view?.destroy()
                view = null
            }
        }
    }
}

internal const val INITIAL_DELAY = 50L
internal fun pollDelay(requested: Int, elapsed: Long): Long {
    val minimum = when {
        elapsed >= 5_000L -> 400
        elapsed >= 1_500L -> 200
        else -> 35
    }
    return requested.coerceIn(minimum, 500).toLong()
}

// Check the origin again on every evaluation. A navigation to another
// website must never get the parser or the list of prior chapter paths.
private val allowed = org.json.JSONArray(ORIGINS).toString()
private val READY = """
    (function(){
        return $allowed.includes(location.origin) && document.body &&
            document.readyState !== 'loading' ? 'ready' : null;
    })()
"""

internal fun runningScript(options: JSONObject) = """
    (function(){
        if (!$allowed.includes(location.origin) || !document.body || document.readyState === 'loading') return null;
        try {
            $PARSER
            window.__sourceRead = createWebReader($options);
            return JSON.stringify(window.__sourceRead());
        } catch(e) {return JSON.stringify({state:'error',message:'Unable to read this page. ' + e.message});}
    })()
""".trimIndent()

private val NEXT_STEP = """
    (function(){
        if (!$allowed.includes(location.origin) || typeof window.__sourceRead !== 'function') return null;
        try {return JSON.stringify(window.__sourceRead());}
        catch(e) {return JSON.stringify({state:'error',message:'The site layout changed. ' + e.message});}
    })()
"""

private fun readResult(raw: String?): JSONObject? {
    if (raw.isNullOrBlank() || raw == "null" || raw == "undefined") return null
    var value: Any? = JSONTokener(raw).nextValue()
    if (value is String) value = JSONTokener(value).nextValue()
    return value as? JSONObject ?: throw IOException("Invalid response from $DISPLAY.")
}
