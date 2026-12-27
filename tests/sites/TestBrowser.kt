package test.sites

import android.webkit.WebView
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.TimeUnit

/**
 * Run the signed extension's simultaneous WebView calls against offline documents.
 * The native callback may return a JSON-quoted string or a raw JavaScript string.
 */
internal class TestBrowser : Closeable {
    private val worker = ProcessBuilder("node.exe", "tests/sites/bridge.mjs")
        .redirectError(ProcessBuilder.Redirect.INHERIT).start()
    private val input = worker.outputStream.bufferedWriter(Charsets.UTF_8)
    private val output = worker.inputStream.bufferedReader(Charsets.UTF_8)

    var html = ""
    var raw = false
    // Simulate the final address after a normal website redirect.
    var redirect: String? = null
    val current: HttpUrl get() = WebView.visited.last().toHttpUrl()
    // Tick 0 checks document readiness, tick 1 installs the reader.
    // A non-null document on a later tick simulates updated page content.
    var route: (HttpUrl, Int) -> String? = { _, tick -> if (tick == 0) html else null }
    private val ticks = mutableMapOf<Int, Int>()
    val active: Int get() = ticks.size

    private fun send(message: JSONObject): JSONObject {
        input.write(message.toString())
        input.newLine()
        input.flush()
        val reply = JSONObject(output.readLine() ?: error("Browser test worker exited"))
        check(!reply.has("error")) { "WebView test failed: ${reply.optString("error")}" }
        return reply
    }

    init {
        check(WebView.evaluate == null && WebView.replies.isEmpty())
        WebView.evaluate = { id, url, code ->
            val tick = ticks.getOrDefault(id, 0)
            val message = JSONObject().put("id", id).put("url", redirect ?: url).put("script", code)
                .put("mode", if (raw) "raw" else "quoted")
            val document = route(url.toHttpUrl(), tick)
            if (tick == 0) check(!document.isNullOrBlank()) { "No offline page for $url" }
            if (document != null) message.put("html", document)
            ticks[id] = tick + 1
            send(message).getString("result")
        }
        WebView.dispose = { id ->
            if (ticks.remove(id) != null)
                check(send(JSONObject().put("dispose", id)).getInt("remaining") == active)
        }
    }

    override fun close() {
        WebView.evaluate = null
        WebView.dispose = null
        input.close()
        if (!worker.waitFor(5, TimeUnit.SECONDS)) {
            worker.destroyForcibly()
            error("Browser test worker did not stop")
        }
        output.close()
        check(worker.exitValue() == 0)
        check(active == 0) { "WebView leaked after test" }
    }
}
