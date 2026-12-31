package app.flickwallet.data.net

import app.flickwallet.data.rpc.Clock
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import app.flickwallet.data.rpc.Http
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

sealed class NetFailure(message: String, cause: Throwable? = null) : IOException(message, cause) {
    class Timeout(cause: Throwable? = null) : NetFailure("timeout", cause)

    class Unreachable(cause: IOException) : NetFailure(cause.message ?: "no connection", cause)

    class RateLimited(val retryAfterMs: Long?) : NetFailure("HTTP 429")

    class Server(val status: Int, val body: String = "") : NetFailure("HTTP $status")

    class Refused(val status: Int, val body: String) : NetFailure("HTTP $status")

    class TooLarge(val limit: Long) : NetFailure("reply over $limit bytes")

    class Malformed(detail: String, cause: Throwable? = null) : NetFailure(detail, cause)
}

object RetryAfter {
    const val MIN_MS = 1_000L
    const val MAX_MS = 300_000L

    fun ms(headers: Headers, nowMs: Long = Clock.System.nowMs(), fallbackMs: Long? = null): Long? {
        val raw = headers["Retry-After"]?.trim()
        val ms = raw?.toLongOrNull()?.times(1000)
            ?: raw?.let { headers.getDate("Retry-After")?.time?.minus(nowMs) }
            ?: fallbackMs
            ?: return null
        return clamp(ms)
    }

    fun clamp(ms: Long): Long = ms.coerceIn(MIN_MS, MAX_MS)
}

class Reply internal constructor(val status: Int, val headers: Headers, val retryAfterMs: Long?, val body: InputStream) {
    fun text(): String = body.readBytes().toString(Charsets.UTF_8)
}

class HttpCall(
    private val client: OkHttpClient? = null,
    private val now: () -> Long = Clock.System::nowMs,
) {

    suspend fun <T> exchange(
        request: Request,
        timeoutMs: Long,
        maxBytes: Long = DEFAULT_MAX_BYTES,
        accept: (Int) -> Boolean = { it in 200..299 },
        retryFallbackMs: (Headers) -> Long? = { null },
        read: (Reply) -> T,
    ): T = suspendCancellableCoroutine { cont ->
        val call = (client ?: Http.client).newCall(request)
        call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(transport(e))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use { r ->
                        val retryAfter = RetryAfter.ms(r.headers, now(), retryFallbackMs(r.headers))
                        val body = Capped(r.body.byteStream(), maxBytes)
                        if (!accept(r.code)) throw statusFailure(r.code, retryAfter, body)
                        read(Reply(r.code, r.headers, retryAfter, body))
                    }
                }
                if (!cont.isActive) return
                result.fold({ cont.resume(it) }, { cont.resumeWithException(it) })
            }
        })
    }

    private fun statusFailure(status: Int, retryAfterMs: Long?, body: InputStream): NetFailure {
        val start = runCatching { body.readNBytes(ERROR_BODY_BYTES).toString(Charsets.UTF_8) }.getOrDefault("")
        return when {
            status == 429 -> NetFailure.RateLimited(retryAfterMs)
            status in 400..499 -> NetFailure.Refused(status, start)
            else -> NetFailure.Server(status, start)
        }
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 4L * 1024 * 1024

        private const val ERROR_BODY_BYTES = 2_048

        fun transport(e: IOException): NetFailure = when {
            e is NetFailure -> e
            e is InterruptedIOException -> NetFailure.Timeout(e)
            else -> NetFailure.Unreachable(e)
        }
    }

    private class Capped(input: InputStream, private val limit: Long) : FilterInputStream(input) {
        private var count = 0L

        private inline fun <T> io(block: () -> T): T = try {
            block()
        } catch (e: IOException) {
            throw transport(e)
        }

        private fun counted(n: Int): Int {
            if (n > 0) {
                count += n
                if (count > limit) throw NetFailure.TooLarge(limit)
            }
            return n
        }

        override fun read(): Int = io { super.read() }.also { if (it >= 0) counted(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = counted(io { super.read(b, off, len) })
        override fun skip(n: Long): Long = io { super.skip(n) }.also { if (it > 0) counted(it.toInt()) }
    }
}
