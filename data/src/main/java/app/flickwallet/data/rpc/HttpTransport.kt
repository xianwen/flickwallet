package app.flickwallet.data.rpc

import java.io.InputStream
import app.flickwallet.data.net.BatchExchange
import app.flickwallet.data.net.HttpCall
import app.flickwallet.data.net.NetFailure
import okhttp3.OkHttpClient

interface HttpTransport {
    suspend fun <T> postJson(exchange: BatchExchange, read: (status: Int, retryAfterMs: Long?, body: InputStream) -> T): T
}

class OkHttpTransport private constructor(
    private val given: OkHttpClient?, private val maxBytes: Long, private val dispatch: HostDispatch?,
    private val now: (() -> Long)? = null,
) : HttpTransport {
    constructor(client: OkHttpClient? = null, maxBytes: Long = MAX_BYTES, now: (() -> Long)? = null) : this(client, maxBytes, null, now)
    internal constructor(dispatch: HostDispatch) : this(null, MAX_BYTES, dispatch)
    private val client: OkHttpClient by lazy { given ?: Http.client }
    private fun httpCall(client: OkHttpClient) = now?.let { HttpCall(client, it) } ?: HttpCall(client)
    private val http by lazy { httpCall(client) }

    override suspend fun <T> postJson(
        exchange: BatchExchange,
        read: (Int, Long?, InputStream) -> T,
    ): T = try {
        val lease = dispatch?.prepare(exchange)
        try {
            val sender = lease?.let { httpCall(it.connected(client)) } ?: http
            exchange.read(sender, maxBytes, read)
        } finally {
            lease?.finish()
        }
    } catch (e: NetFailure) {
        if (e is NetFailure.Unreachable && e.cause is HostDispatch.Unsent) throw checkNotNull(e.cause)
        throw when (e) {
            is NetFailure.Timeout -> RpcException.Timeout()
            is NetFailure.TooLarge, is NetFailure.Malformed -> RpcException.Malformed(e)
            else -> RpcException.Network(e)
        }
    }

    companion object {
        const val MAX_BYTES = 16L * 1024 * 1024
    }
}
