package app.flickwallet.data.btc

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import app.flickwallet.data.health.HostState
import app.flickwallet.data.net.FailureGate
import app.flickwallet.data.net.reasonOf
import app.flickwallet.data.net.ResumeGrace

import app.flickwallet.data.net.SlowRule
class BtcServers(
    private val now: () -> Long = System::currentTimeMillis,
    private val mono: () -> Long = { System.nanoTime() / 1_000_000 },
    private val grace: ResumeGrace = ResumeGrace.shared,
) {
    private data class Row(val answer: HostState? = null, val down: HostState? = null, val heldUntilMs: Long = 0L, val latencyMs: Long? = null)

    private val _rows = MutableStateFlow<Map<String, Row>>(emptyMap())
    val changes: StateFlow<*> = _rows

    fun status(): Map<String, HostState> {
        val at = now()
        return _rows.value.mapNotNull { (h, r) ->
            val s = when {
                r.down != null && gate(h).down -> r.down
                r.heldUntilMs > at -> HostState(h, HostState.State.RATE_LIMITED)
                else -> r.answer
            }
            s?.let { h to it }
        }.toMap()
    }

    private val _lastAnswerAtMs = MutableStateFlow<Long?>(null)

    val lastAnswerAtMs: StateFlow<Long?> = _lastAnswerAtMs

    private val gates = java.util.concurrent.ConcurrentHashMap<String, FailureGate>()

    private val pendingError = java.util.concurrent.ConcurrentHashMap<String, HostState.Reason>()

    private fun gate(host: String) = gates.getOrPut(host) { FailureGate(grace, mono) }

    private val slowRules = java.util.concurrent.ConcurrentHashMap<String, SlowRule>()

    suspend fun <T> measure(host: String, block: suspend () -> T): T {
        val gate = gate(host)
        val t0 = mono()
        gate.begin()
        try {
            return block().also { answered(host, mono() - t0) }
        } catch (e: BtcIndexerException) {
            val hold = e.retryAfterMs
            when {
                e.unreachable -> failed(host, HostState.Reason.NO_ANSWER)
                hold != null -> limited(host, hold)
                e.rejected -> answered(host, mono() - t0)
                else -> failed(host, reasonOf(e))
            }
            throw e
        } finally {
            if (gate.end()) showDown(host)
        }
    }

    private fun failed(host: String, reason: HostState.Reason) {
        val gate = gate(host)
        if (gate.failure()) {
            pendingError[host] = reason
            if (gate.down) showDown(host)
        }
    }

    private fun answered(host: String, latencyMs: Long) {
        val at = now()
        gate(host).success()
        pendingError.remove(host)
        _lastAnswerAtMs.value = at
        val counted = !grace.active()
        val rule = slowRules.getOrPut(host) { SlowRule() }
        val slow = synchronized(rule) {
            if (counted) rule.record(latencyMs)
            rule.slow
        }
        val state = HostState(host, if (slow) HostState.State.SLOW else HostState.State.UP)
        _rows.update { m -> m + (host to (m[host] ?: Row()).let { r -> r.copy(answer = state, down = null, latencyMs = if (counted) latencyMs else r.latencyMs) }) }
    }

    private fun limited(host: String, holdMs: Long) {
        val until = now() + holdMs
        _rows.update { m -> m + (host to (m[host] ?: Row()).let { r -> r.copy(down = null, heldUntilMs = maxOf(r.heldUntilMs, until)) }) }
    }

    private fun showDown(host: String) {
        val row = HostState(host, HostState.State.DOWN, pendingError[host] ?: HostState.Reason.NO_ANSWER, now())
        _rows.update { m -> if (!gate(host).down) m else m + (host to (m[host] ?: Row()).copy(down = row)) }
    }
}

class MeasuredIndexer(private val inner: BtcIndexer, private val servers: BtcServers) : BtcIndexer {
    override val host: String get() = inner.host
    override suspend fun tipHeight(): Long = servers.measure(host) { inner.tipHeight() }
    override suspend fun txCount(address: String): Int = servers.measure(host) { inner.txCount(address) }
    override val hasCounts: Boolean get() = inner.hasCounts
    override suspend fun counts(address: String): BtcAddressCounts? = servers.measure(host) { inner.counts(address) }
    override suspend fun scanStats(address: String): BtcAddressStats = servers.measure(host) { inner.scanStats(address) }
    override suspend fun txs(address: String, maxConfirmed: Int): List<BtcTx> = servers.measure(host) { inner.txs(address, maxConfirmed) }
    override suspend fun history(address: String, maxConfirmed: Int): BtcHistory = servers.measure(host) { inner.history(address, maxConfirmed) }
    override suspend fun utxos(address: String): List<BtcIndexedUtxo> = servers.measure(host) { inner.utxos(address) }
    override suspend fun feeEstimates(): Map<Int, Double> = servers.measure(host) { inner.feeEstimates() }
    override suspend fun broadcast(rawHex: String): String = servers.measure(host) { inner.broadcast(rawHex) }
    override suspend fun txState(txid: String): BtcTxState? = servers.measure(host) { inner.txState(txid) }

    override fun onNetworkBack() = inner.onNetworkBack()
    override fun reject(host: String) = inner.reject(host)
    override fun busyForMs(): Long = inner.busyForMs()
}

data class BtcServerRole(val host: String, val inUse: Boolean, val untilMs: Long?)
