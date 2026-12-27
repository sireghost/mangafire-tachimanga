package eu.kanade.tachiyomi.extension.all.mangafireweb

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
    // Only chapter lists change MangaFire's shared language preference. Keep
    // them serial, but let a search or a reader open during a library refresh.
    private val language = Semaphore(1)
    private val browsing = Semaphore(2)
    private val reader = Semaphore(1)

    override suspend fun read(url: String, options: JSONObject): JSONObject {
        require(url.startsWith("$SITE/browse?") || url.startsWith("$SITE/title/"))
        return when {
            options.optString("action") == "reader" -> reader.withPermit { open(url, options) }
            options.optBoolean("chapters") -> language.withPermit {
                browsing.withPermit { open(url, options) }
            }
            else -> browsing.withPermit { open(url, options) }
        }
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
            throw IOException("MangaFire Web could not load the site. ${e.message.orEmpty()}", e)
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
                            // Catalog and chapter-list metadata only need the
                            // image attributes. Readers rely on lazy loading.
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
                        val web = view ?: throw IOException("MangaFire WebView closed.")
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
                if (now - advanced > 30_000_000_000L || now - started > 300_000_000_000L) {
                    throw IOException("MangaFire timed out while loading $stage. Open it in WebView and try again.")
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
                    "error" -> throw IOException("MangaFire: ${data.optString("message")}")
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

internal const val INITIAL_DELAY = 100L
internal fun pollDelay(requested: Int, elapsed: Long): Long =
    when {
        elapsed >= 5_000L -> 400L
        elapsed >= 1_500L -> 200L
        else -> requested.coerceIn(35, 200).toLong()
    }

// Keep sending a tiny probe until WebKit has a real document. On a slow
// connection this avoids resending the full script at every navigation tick.
internal const val READY = """
    (function(){
        return location.origin === 'https://mangafire.to' && document.body &&
            document.readyState !== 'loading' ? 'ready' : null;
    })()
"""

// No native JavaScript bridge is exposed to web content. Cross-origin redirects
// never receive the caller's options or the list of previously known chapters.
internal fun runningScript(options: JSONObject): String = """
    (function(){
        if (location.origin !== '$SITE' || !document.body || document.readyState === 'loading') return null;
        try {
            $MANGA_FIRE_SCRIPT
            window.__mfWebRead = makeMangaFireReader($options);
            return JSON.stringify(window.__mfWebRead());
        } catch (e) {return JSON.stringify({state:'error',message:'Unable to read this MangaFire page. ' + e.message});}
    })()
""".trimIndent()

internal const val NEXT_STEP = """
    (function(){
        if (location.origin !== 'https://mangafire.to' || typeof window.__mfWebRead !== 'function') return null;
        try {return JSON.stringify(window.__mfWebRead());}
        catch(e) {return JSON.stringify({state:'error',message:'The MangaFire page changed. ' + e.message});}
    })()
"""
