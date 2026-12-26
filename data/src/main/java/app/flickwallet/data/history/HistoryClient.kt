package app.flickwallet.data.history

import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.net.HttpCall
import app.flickwallet.data.net.NetFailure
import app.flickwallet.data.net.RetryAfter
import app.flickwallet.data.net.refusal
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.rpc.Http
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

import app.flickwallet.data.eth.SourceCatalog
import app.flickwallet.data.net.PageExchange
import app.flickwallet.data.net.PageRequest
import app.flickwallet.sync.provider.PageProvider
class HistoryException(
    message: String,
    val failure: HistoryFailure,
    val retryAfterMs: Long? = null,
    val local: Boolean = false,
    cause: Throwable? = null,
) : Exception(message, cause)

class HistoryClient(
    private val baseUrl: String,
    private val client: OkHttpClient = Http.client,
    val timeoutMs: Long = 45_000,
    private val clock: Clock = Clock.System,
    val gate: HostGate = HostGate(clock),
) {
    val sourceVersion get() = SourceCatalog.VERSION
    val host: String get() = baseUrl.toHttpUrl().host

    val retryAtMs: Long get() = gate.hostWaitUntilMs

    fun holdUntil(atMs: Long) = gate.holdUntil(atMs)

    suspend fun get(path: String, params: Map<String, String> = emptyMap(), timeoutMs: Long = this.timeoutMs): JsonValue {
        val body = gate.health.attempt {
            try {
                provider.read({
                    val url = (baseUrl.trimEnd('/') + path).toHttpUrl().newBuilder().apply {
                        params.forEach { (k, v) -> addQueryParameter(k, v) }
                    }.build()
                    val request = Request.Builder().url(url).header("Accept", "application/json").build()
                    PageRequest(request, timeoutMs)
                }, exchange::read).also {
                    gate.health.onSuccess(0, slowSample = false)
                    gate.limiter.answered()
                }
            } catch (e: NetFailure) {
                gate.health.onFailure(e, breaker = e !is NetFailure.RateLimited)
                throw failure(e)
            }
        }
        return try {
            JsonValue.parse(body)
        } catch (e: Exception) {
            throw HistoryException("bad JSON", HistoryFailure.Unexpected, cause = NetFailure.Malformed("bad JSON", e))
        }
    }

    companion object {
        const val MAX_WAIT_MS = RetryAfter.MAX_MS

        private const val DEFAULT_WAIT_MS = 10_000L
    }

    private val exchange = PageExchange(HttpCall(client, clock::nowMs))
    private val provider = PageProvider(
        gate::hostWaitLeftMs, gate::pace,
        { HistoryException("held (waiting)", gate.hostWaitWhy, it, local = true) },
        gate::holdUntil, clock::nowMs, DEFAULT_WAIT_MS,
    )

    private fun failure(e: NetFailure): HistoryException = when (e) {
        is NetFailure.RateLimited -> {
            val wait = provider.limited(e.retryAfterMs)
            HistoryException("HTTP 429", HistoryFailure.RateLimited, wait, cause = e)
        }
        is NetFailure.Server -> HistoryException("HTTP ${e.status}", if (e.status in 500..599) HistoryFailure.Server(e.status) else HistoryFailure.Unexpected, cause = e)
        is NetFailure.Refused -> if (refusal(e.status)) HistoryException("HTTP ${e.status}", HistoryFailure.Blocked, gate.limiter.refused(), cause = e)
            else HistoryException("HTTP ${e.status}", HistoryFailure.Unexpected, cause = e)
        is NetFailure.Timeout -> HistoryException(e.message ?: "timeout", HistoryFailure.Timeout, cause = e)
        is NetFailure.Unreachable -> HistoryException(e.message ?: "network error", HistoryFailure.Offline, cause = e)
        is NetFailure.TooLarge, is NetFailure.Malformed -> HistoryException(e.message ?: "bad answer", HistoryFailure.Unexpected, cause = e)
    }
}
