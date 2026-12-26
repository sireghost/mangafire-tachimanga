@file:Suppress("UNUSED_PARAMETER")
@file:JvmName("OkHttpExtensionsKt")

package eu.kanade.tachiyomi.network

import okhttp3.Call
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import rx.Observable

// Host transport substitutes for offline tests. Model classes, source interfaces
// and the HttpSource implementation come from Tachimanga's pinned source tree.
class NetworkHelper {
    val client = OkHttpClient()
}

fun GET(url: String, headers: Headers): Request = Request.Builder().url(url).headers(headers).build()
fun Call.asObservableSuccess(): Observable<Response> = error("Unexpected network access")
fun OkHttpClient.newCachelessCallWithProgress(request: Request, listener: ProgressListener): Call = newCall(request)
// Offline tests can supply real HTML responses from a local fixture. No HTTP
// request is allowed through this test double, even after a test failure.
object TransportFixture {
    var reply: (Request) -> Response = { error("Unexpected network access") }
}
suspend fun Call.await(): Response = TransportFixture.reply(request())
suspend fun Call.awaitSuccess(): Response = await().also { check(it.isSuccessful) }
