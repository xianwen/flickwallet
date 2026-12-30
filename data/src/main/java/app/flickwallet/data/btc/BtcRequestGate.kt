package app.flickwallet.data.btc

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import java.util.concurrent.ConcurrentHashMap
import app.flickwallet.data.net.HostCaps
import app.flickwallet.data.net.HostLimiter
import app.flickwallet.data.net.NetFailure
import app.flickwallet.data.net.RateWindow
import app.flickwallet.data.net.RequestSlots
import app.flickwallet.data.rpc.Clock

data class BtcRequestOwner(val walletId: Long?, val send: Boolean = false) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BtcRequestOwner>
}

class BtcRequestGate(
    permits: Int = BtcNetwork.SLOTS,
    private val caps: HostCaps = BtcNetwork.SERVER_CAPS,
    private val clock: Clock = Clock.System,
    private val windows: Map<String, RateWindow> = BtcNetwork.WINDOWS,
) {
    @Volatile var visibleWallet: Long? = null

    val counter = BtcRequestCounter()

    private val mono = object : Clock {
        override fun nowMs() = clock.monoMs()
        override fun monoMs() = clock.monoMs()
    }
    private val slots = RequestSlots(permits)
    private val limiters = ConcurrentHashMap<String, HostLimiter>()

    fun limiter(host: String?): HostLimiter = limiters.getOrPut(host ?: NO_HOST) {
        HostLimiter(host ?: NO_HOST, if (host == null) HostCaps() else caps.copy(window = windows[host]), clock = mono, slots = slots)
    }

    fun holdFor(host: String, ms: Long) = limiter(host).hold(mono.nowMs() + ms)

    fun foreground(owner: BtcRequestOwner?): Boolean = owner != null && (owner.send || (owner.walletId != null && owner.walletId == visibleWallet))

    val inFlightNow: Int get() = slots.inFlightNow

    fun hasBudget(host: String): Boolean = limiter(host).hasBudget()

    suspend fun <T> pass(owner: BtcRequestOwner?, block: suspend () -> T): T = pass(owner, null, "other", block)

    suspend fun <T> pass(owner: BtcRequestOwner?, host: String?, kind: String, block: suspend () -> T): T =
        limiter(host).pass({ foreground(owner) }) {
            counter.add(owner?.walletId, host ?: "?", kind)
            block()
        }

    suspend fun token(owner: BtcRequestOwner?, host: String, kind: String) {
        limiter(host).token()
        counter.add(owner?.walletId, host, kind)
    }

    private companion object {
        const val NO_HOST = "?"
    }
}

class BtcRequestCounter {
    private val counts = HashMap<Long?, HashMap<String, Int>>()

    @Synchronized fun add(walletId: Long?, host: String, kind: String) {
        val m = counts.getOrPut(walletId) { HashMap() }
        for (k in listOf("$host", "$host $kind")) m[k] = (m[k] ?: 0) + 1
    }

    @Synchronized fun take(walletId: Long?): Map<String, Int> = counts.remove(walletId).orEmpty().toSortedMap()

    @Synchronized fun total(): Int = counts.values.sumOf { m -> m.filterKeys { ' ' !in it }.values.sum() }
}

class GatedIndexer(private val inner: BtcIndexer, private val gate: BtcRequestGate) : BtcIndexer {
    override val host: String get() = inner.host

    private val guessedRun = java.util.concurrent.atomic.AtomicInteger(0)

    private suspend fun <T> g(kind: String, block: suspend () -> T): T {
        val limiter = gate.limiter(inner.host)
        return try {
            gate.pass(kotlin.coroutines.coroutineContext[BtcRequestOwner], inner.host, kind, block).also { guessedRun.set(0) }
        } catch (e: NetFailure.RateLimited) {
            throw BtcIndexerException("HTTP 429 (held)", retryAfterMs = e.retryAfterMs ?: limiter.waitLeftMs(), cause = e)
        } catch (e: BtcIndexerException) {
            val rate = e.retryAfterMs != null && !e.unreachable
            val out = if (rate && e.retryAfterGuessed) e.waiting(guessedHoldMs(guessedRun.incrementAndGet())) else e
            if (!rate) guessedRun.set(0)
            if (rate) gate.holdFor(inner.host, out.retryAfterMs!!)
            throw out
        }
    }

    private fun guessedHoldMs(run: Int): Long =
        (EsploraIndexer.DEFAULT_429_MS shl (run - 1).coerceIn(0, 10)).coerceAtMost(FailoverIndexer.RATE_HOLD_MAX_MS)
    override suspend fun tipHeight() = g("tip") { inner.tipHeight() }
    override suspend fun txCount(address: String) = g("txCount") { inner.txCount(address) }
    override val hasCounts: Boolean get() = inner.hasCounts
    override suspend fun counts(address: String) = g("txCount") { inner.counts(address) }
    override suspend fun scanStats(address: String) = g("txCount") { inner.scanStats(address) }
    override suspend fun txs(address: String, maxConfirmed: Int) = g("txs") { inner.txs(address, maxConfirmed) }
    override suspend fun history(address: String, maxConfirmed: Int) = g("txs") { inner.history(address, maxConfirmed) }
    override suspend fun utxos(address: String) = g("utxos") { inner.utxos(address) }
    override suspend fun feeEstimates() = g("fees") { inner.feeEstimates() }
    override suspend fun broadcast(rawHex: String) = g("broadcast") { inner.broadcast(rawHex) }
    override suspend fun txState(txid: String) = g("txState") { inner.txState(txid) }
    override fun busyForMs(): Long = gate.limiter(inner.host).waitLeftMs()
}
