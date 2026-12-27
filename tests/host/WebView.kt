package android.webkit

import android.content.Context
import java.util.LinkedList

// Desktop callback simulator. These classes are never included in the extension.
fun interface ValueCallback<T> { fun onReceiveValue(result: T) }
open class WebViewClient
class WebSettings {
    var javaScriptEnabled = false
    var domStorageEnabled = false
    var loadsImagesAutomatically = true
    var allowFileAccess = true
    var allowContentAccess = true
}

class WebView(val context: Context) {
    private val id = nextId++
    val settings = WebSettings()
    lateinit var webViewClient: WebViewClient
    private var closed = false
    private lateinit var pageUrl: String

    fun loadUrl(url: String) {
        check(context is android.app.Application)
        check(settings.javaScriptEnabled && settings.domStorageEnabled)
        check(!settings.allowFileAccess && !settings.allowContentAccess)
        check(this::webViewClient.isInitialized)
        pageUrl = url
        visited.add(url)
        imageLoading.add(settings.loadsImagesAutomatically)
    }

    fun evaluateJavascript(code: String, callback: ValueCallback<String?>) {
        check(!closed)
        if (scripts.size == 16) scripts.removeAt(0)
        scripts.add(code)
        // A missing callback and an explicit Java null are different events.
        if (replies.isNotEmpty()) callback.onReceiveValue(replies.removeFirst())
        else evaluate?.invoke(id, pageUrl, code, settings.loadsImagesAutomatically)?.let(callback::onReceiveValue)
    }

    fun destroy() {
        check(!closed)
        closed = true
        destroyed++
        dispose?.invoke(id)
    }

    companion object {
        val visited = mutableListOf<String>()
        val imageLoading = mutableListOf<Boolean>()
        val scripts = mutableListOf<String>()
        val replies = LinkedList<String?>()
        private var nextId = 0
        var evaluate: ((Int, String, String, Boolean) -> String)? = null
        var dispose: ((Int) -> Unit)? = null
        var destroyed = 0
    }
}
