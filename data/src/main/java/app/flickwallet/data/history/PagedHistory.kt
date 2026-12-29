package app.flickwallet.data.history

import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import app.flickwallet.data.sync.DispatchWindow
import app.flickwallet.core.ChainKind
import app.flickwallet.data.sync.ReadOrder
import app.flickwallet.data.net.HostCaps
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.net.HostLimiter

interface PagedHistory {
    val pauseMs: Long

    val gate: HostGate? get() = null

    val recheckAfterMs: Long? get() = null

    suspend fun streams(walletId: Long): List<String>

    suspend fun eligible(walletId: Long): List<String> = streams(walletId)

    suspend fun account(walletId: Long): String? = null

    suspend fun next(walletId: Long, stream: String, pace: suspend () -> Unit): FirstResult
}

class PagedHistoryPass(private val clock: Clock) {
    private val gates = ConcurrentHashMap<ChainKind, HostGate>()
    private val doneUntil = ConcurrentHashMap<String, Long>()

    private fun done(key: String) = doneUntil[key]?.let { clock.nowMs() < it } == true

    private val known = ConcurrentHashMap<String, List<String>>()
    private val accounts = ConcurrentHashMap<String, String>()
    @Volatile private var walking = emptyMap<ChainKind, List<String>>()

    private fun gate(kind: ChainKind, source: PagedHistory): HostGate =
        source.gate?.also { gates[kind] = it } ?: gates.getOrPut(kind) { HostGate(clock, HostCaps(pauseMs = source.pauseMs), elapsed = true) }

    private fun walletKey(id: Long, kind: ChainKind) = "$id/${kind.name.lowercase()}"

    private fun key(id: Long, kind: ChainKind, stream: String) = "${walletKey(id, kind)}/$stream"

    data class Status(val pending: List<String>, val failures: Map<String, HostGate.Failure>, val hostWaitUntilMs: Long, val retrying: Boolean, val hostWaitWhy: HistoryFailure = HistoryFailure.RateLimited)

    fun status(kind: ChainKind, walletId: Long): Status? {
        val streams = known[walletKey(walletId, kind)] ?: return null
        val g = gates[kind] ?: return null
        val pending = streams.filter { !done(key(walletId, kind, it)) }
        val failures = pending.mapNotNull { s -> g.failure(key(walletId, kind, s))?.let { s to it } }.toMap()
        return Status(pending, failures, g.hostWaitUntilMs, g.retrying, g.hostWaitWhy)
    }

    fun forget(prefix: String) {
        doneUntil.keys.removeIf { it.startsWith(prefix) }
        known.keys.removeIf { it.startsWith(prefix) }
        accounts.keys.removeIf { it.startsWith(prefix) }
        gates.values.forEach { it.forget(prefix) }
    }

    suspend fun run(
        chains: List<Triple<ChainKind, PagedHistory, suspend () -> Unit>>, wallets: List<Long>, deadline: Long,
        elapsedDeadline: Long = if (deadline == Long.MAX_VALUE) deadline else clock.elapsedMs() + (deadline - clock.nowMs()),
        order: (ChainKind, Long) -> CoroutineContext? = { _, _ -> null },
        stop: () -> Boolean = { false },
    ): Boolean {
        walking = chains.associate { (kind) -> kind to wallets.map { walletKey(it, kind) } }
        for (id in wallets) for ((kind, source, idle) in chains) walk(id, kind, source, idle, order) { !stop() && clock.elapsedMs() < elapsedDeadline }
        return chains.any { (kind, source) ->
            val g = gate(kind, source)
            g.hostWaitLeftMs() <= 0 && wallets.any { id -> known[walletKey(id, kind)].orEmpty().any { open(g, key(id, kind, it)) } }
        }
    }

    fun wakeAtMs(): Long? = walking.mapNotNull { (kind, wallets) ->
        val g = gates[kind] ?: return@mapNotNull null
        if (wallets.none { wallet -> known[wallet].orEmpty().any { !done("$wallet/$it") } }) null else g.nextRetryAtMs() ?: clock.nowMs()
    }.minOrNull()

    private fun open(g: HostGate, k: String) = !done(k) && g.due(k)

    private suspend fun walk(id: Long, kind: ChainKind, source: PagedHistory, idle: suspend () -> Unit, order: (ChainKind, Long) -> CoroutineContext?, inTime: () -> Boolean) {
        val g = gate(kind, source)
        val account = source.account(id)
        val previous = if (account == null) accounts.remove(walletKey(id, kind)) else accounts.put(walletKey(id, kind), account)
        if (previous != account) {
            val prefix = walletKey(id, kind) + "/"
            doneUntil.keys.removeIf { it.startsWith(prefix) }
            g.forget(prefix)
        }
        val walked = mutableSetOf<String>()
        while (true) {
            val streams = source.eligible(id)
            val prior = known.put(walletKey(id, kind), streams)
            for (lost in prior.orEmpty() - streams.toSet()) {
                val k = key(id, kind, lost)
                doneUntil.remove(k)
                g.succeeded(k)
            }
            val fresh = streams.filter { it !in walked }
            if (fresh.isEmpty()) return
            walked += fresh
            for (stream in fresh) {
                val k = key(id, kind, stream)
                while (inTime() && open(g, k) && g.hostWaitLeftMs() <= 0) {
                    idle()
                    if (!inTime()) return
                    val context = order(kind, id) ?: EmptyCoroutineContext
                    val turn = context[ReadOrder]
                    val r = try {
                        turn?.requireActive()
                        withContext(DispatchWindow.page(inTime) + context) { source.next(id, stream, g::pace).also { turn?.requireActive() } }
                    } catch (_: DispatchWindow.End) {
                        return
                    } catch (e: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        if (turn?.current?.invoke() != false) throw e
                        return
                    } catch (e: Exception) {
                        FirstResult.Failed.from(e)
                    }
                    when (r) {
                        FirstResult.Done -> {
                            doneUntil[k] = source.recheckAfterMs?.let { clock.nowMs() + it.coerceAtLeast(1) } ?: Long.MAX_VALUE
                            g.succeeded(k)
                            break
                        }
                        FirstResult.More -> g.succeeded(k)
                        is FirstResult.Failed -> {
                            val wait = r.retryAfterMs
                            val why = if (r.failure == HistoryFailure.Blocked) HostLimiter.Hold.REFUSED else HostLimiter.Hold.RATE_LIMIT
                            if (wait != null) g.limiter.holdFor(wait, why) else g.failed(k, r.failure)
                            break
                        }
                    }
                }
            }
        }
    }
}
