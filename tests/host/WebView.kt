package android.webkit

import android.content.Context
import java.util.ArrayDeque

// Desktop callback simulator. These classes are never included in the extension.
fun interface ValueCallback<T> { fun onReceiveValue(result: T) }
open class WebViewClient
class WebSettings {
    var javaScriptEnabled = false
    var domStorageEnabled = false
    var allowFileAccess = true
    var allowContentAccess = true
}

class WebView(val context: Context) {
    val settings = WebSettings()
    lateinit var webViewClient: WebViewClient
    private var closed = false

    fun loadUrl(url: String) {
        check(context is android.app.Application)
        check(settings.javaScriptEnabled && settings.domStorageEnabled)
        check(!settings.allowFileAccess && !settings.allowContentAccess)
        check(this::webViewClient.isInitialized)
        visited.add(url)
    }

    fun evaluateJavascript(code: String, callback: ValueCallback<String>) {
        check(!closed)
        scripts.add(code)
        if (replies.isNotEmpty()) callback.onReceiveValue(replies.removeFirst())
    }

    fun destroy() {
        check(!closed)
        closed = true
        destroyed++
    }

    companion object {
        val visited = mutableListOf<String>()
        val scripts = mutableListOf<String>()
        val replies = ArrayDeque<String>()
        var destroyed = 0
    }
}
