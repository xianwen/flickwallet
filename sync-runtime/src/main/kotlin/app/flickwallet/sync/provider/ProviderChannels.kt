package app.flickwallet.sync.provider

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import app.flickwallet.data.rpc.Backoff

import app.flickwallet.data.sync.PageMailbox
private object Admitted : ProviderNode {
    override val isolated = false
    override val probeDue = false
    override val cost = 0.0
    override val pages = false
    override val origin = ""
    override fun claimProbe() = true
}

internal suspend fun <P : Any, T> admitted(peer: P, block: suspend (Attempt<P>) -> T) =
    Attempt.run(peer, Admitted, block)

class PageProvider(
    private val remaining: () -> Long,
    private val pace: suspend () -> Unit,
    private val waiting: (Long) -> Throwable,
    private val hold: (Long) -> Unit,
    private val now: () -> Long,
    private val fallback: Long,
) {
    private fun checkHost() {
        val left = remaining()
        if (left > 0) throw waiting(left)
    }

    suspend fun <Q : Any, T> read(request: () -> Q, exchange: suspend (Attempt.Dispatch<Q>) -> T): T {
        checkHost()
        pace()
        checkHost()
        val query = request()
        PageMailbox.admitPromotion(kotlin.coroutines.coroutineContext)
        return admitted(query) { exchange(it.dispatch(query, query)) }
    }

    fun limited(retry: Long?): Long {
        val delay = retry ?: fallback
        hold(now() + delay)
        return delay
    }
}

class StreamProvider<P : Any>(
    private val peers: () -> List<P>, private val capable: (P) -> Boolean,
    private val nanos: () -> Long, private val minHealthyMs: Long, private val retryAllMs: Long,
    private val backoff: Backoff,
) {
    suspend fun run(scope: CoroutineScope, unavailable: suspend () -> Unit, connect: suspend (Attempt<P>) -> Boolean) {
        var index = 0
        var failures = 0
        while (scope.isActive) {
            val list = peers().filter(capable)
            if (list.isEmpty()) {
                unavailable()
                delay(retryAllMs)
                continue
            }
            val peer = list[index % list.size]
            val started = nanos()
            val subscribed = admitted(peer, connect)
            val livedMs = (nanos() - started) / 1_000_000
            if (subscribed && livedMs >= minHealthyMs) {
                backoff.reset()
                failures = 0
            } else {
                failures++
            }
            if (failures >= 3) {
                failures = 0
                backoff.reset()
                index++
                if (index % list.size == 0) {
                    unavailable()
                    delay(retryAllMs)
                    continue
                }
            }
            delay(backoff.next())
        }
    }
}

object SetupProbe {
    suspend fun <Q : Any, T> inspect(query: Q, exchange: suspend (Attempt.Dispatch<Q>) -> T): T =
        admitted(query) { exchange(it.dispatch(query, query)) }

    suspend fun groupLimit(works: suspend (Int) -> Boolean) = when {
        works(4) -> 100
        works(3) -> 3
        else -> 1
    }
}
