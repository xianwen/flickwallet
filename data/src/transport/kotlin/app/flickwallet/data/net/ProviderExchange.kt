package app.flickwallet.data.net

import app.flickwallet.sync.provider.DispatchReceiver
import app.flickwallet.sync.provider.Attempt
import okhttp3.Request

class ExchangeRequest(val request: Request, val timeoutMs: Long, val maxBytes: Long)

class ProviderExchange private constructor(
    private val grant: Attempt.Dispatch<ExchangeRequest>, private val query: ExchangeRequest,
) {
    private val spent = java.util.concurrent.atomic.AtomicBoolean()

    suspend fun text(): String {
        check(spent.compareAndSet(false, true))
        DispatchReceiver.requireLive(grant)
        return http.exchange(query.request, query.timeoutMs, query.maxBytes) { it.text() }
    }

    companion object {
        private val http by lazy { HttpCall() }

        fun start(grant: Attempt.Dispatch<ExchangeRequest>): ProviderExchange = try {
            ProviderExchange(grant, DispatchReceiver.take(grant))
        } catch (_: Attempt.ProbeUnavailable) {
            throw NetFailure.Unreachable(java.io.IOException("breaker open"))
        }
    }
}
