package app.flickwallet.data.net

import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import app.flickwallet.sync.provider.Attempt
import app.flickwallet.sync.provider.DispatchReceiver
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

class PostRequest(val url: String, bytes: ByteArray, val timeoutMs: Long, val host: String,
    val burst: Int, val maxBatch: Int, methods: List<String>,
) {
    val methods = methods.toList()
    private val payload = bytes.copyOf()
    val byteCount get() = payload.size
    fun bytes() = payload.copyOf()
}

class BatchExchange private constructor(
    private val grant: Attempt.Dispatch<PostRequest>, private val post: PostRequest,
) {
    private val sent = AtomicBoolean()
    val byteCount get() = post.byteCount
    val timeoutMs get() = post.timeoutMs
    val url get() = post.url
    val host get() = post.host
    val burst get() = post.burst
    val maxBatch get() = post.maxBatch
    val methods get() = post.methods
    fun bytes() = post.bytes()

    suspend fun <T> read(http: HttpCall, cap: Long, decode: (Int, Long?, InputStream) -> T): T {
        check(sent.compareAndSet(false, true))
        DispatchReceiver.requireLive(grant)
        val request = Request.Builder().url(post.url).post(post.bytes().toRequestBody(json)).build()
        return http.exchange(request, post.timeoutMs, cap, accept = { true }) { r ->
            decode(r.status, r.retryAfterMs, r.body)
        }
    }

    companion object {
        private val json = "application/json".toMediaType()
        fun start(grant: Attempt.Dispatch<PostRequest>) = BatchExchange(grant, DispatchReceiver.take(grant))
    }
}

class PageRequest(val request: Request, val timeoutMs: Long)

class PageExchange(private val http: HttpCall) {
    suspend fun read(grant: Attempt.Dispatch<PageRequest>): String {
        val query = DispatchReceiver.take(grant)
        return http.exchange(query.request, query.timeoutMs, retryFallbackMs = { it["x-ratelimit-reset"]?.toLongOrNull() }) { it.text() }
    }
}

class StreamRequest(val request: Request, val listener: WebSocketListener, val greeting: String? = null)

class StreamExchange private constructor(
    private val grant: Attempt.Dispatch<StreamRequest>, private val socket: WebSocket,
) {
    fun send(frame: String): Boolean {
        DispatchReceiver.requireLive(grant)
        return socket.send(frame)
    }

    fun close(code: Int, reason: String?) = socket.close(code, reason)
    fun cancel() = socket.cancel()

    companion object {
        fun connect(client: OkHttpClient, grant: Attempt.Dispatch<StreamRequest>): StreamExchange {
            val query = DispatchReceiver.take(grant)
            val listener = if (query.greeting == null) query.listener else object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(query.greeting)
                }

                override fun onMessage(webSocket: WebSocket, text: String) = query.listener.onMessage(webSocket, text)
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                    query.listener.onFailure(webSocket, t, response)
            }
            return StreamExchange(grant, client.newWebSocket(query.request, listener))
        }

        fun <T> inspect(client: OkHttpClient, grant: Attempt.Dispatch<Request>, read: (Response) -> T): T =
            client.newCall(DispatchReceiver.take(grant)).execute().use(read)
    }
}
