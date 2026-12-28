package app.flickwallet.data.update

import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.net.HttpCall
import app.flickwallet.data.net.NetFailure
import app.flickwallet.data.rpc.Http
import okhttp3.OkHttpClient
import okhttp3.Request

class UpdateFeed(
    private val debug: Boolean,
    private val base: String = URL,
    client: OkHttpClient = Http.client.newBuilder().followRedirects(false).build(),
) {
    private val http = HttpCall(client)

    suspend fun latest(): String {
        val request = Request.Builder().url(url(debug, base)).header("User-Agent", USER_AGENT).build()
        return http.exchange(request, TIMEOUT_MS, MAX_BYTES, accept = { it == 200 }) { reply ->
            val body = runCatching { JsonValue.parse(reply.text()) }.getOrElse { e ->
                if (e is NetFailure) throw e
                throw NetFailure.Malformed("not JSON", e)
            }
            val version = (body as? JsonValue.Obj)?.fields?.get("version")?.stringOrNull
            version?.takeIf { AppVersion.parse(it) != null } ?: throw NetFailure.Malformed("no usable version")
        }
    }

    companion object {
        const val URL = "https://flickwallet.app/app/latest.json"
        const val USER_AGENT = "FlickWallet-App"
        const val TIMEOUT_MS = 6_000L
        const val MAX_BYTES = 16L * 1024

        fun url(debug: Boolean, base: String = URL) = if (debug) "$base?internal=1" else base
    }
}
