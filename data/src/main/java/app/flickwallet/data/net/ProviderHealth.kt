package app.flickwallet.data.net

import app.flickwallet.data.rpc.Clock

class ProviderHealth(private val clock: Clock, private val grace: ResumeGrace = ResumeGrace.shared) {
    val gate = FailureGate(grace)

    val down: Boolean get() = gate.down

    private var rankLatencyMs = RANK_PRIOR_MS

    @get:Synchronized
    var latencyMs: Long? = null
        private set
    private var countedEwma: Double? = null
    private val slowRule = SlowRule()

    @get:Synchronized
    val slow: Boolean get() = slowRule.slow
    private val window = ArrayDeque<Boolean>()
    private val latencies = ArrayDeque<Long>()
    var headLag = 0L
        private set
    var lastError: String? = null
        private set
    var lastErrorAtMs = 0L
        private set
    var lastOkAtMs = 0L
        private set
    var lastCallFailed = false
        private set
    private var failuresInRow = 0
    private var nextProbeAtMs = 0L

    @get:Synchronized
    val breakerOpen: Boolean get() = failuresInRow >= BREAKER_FAILURES

    @Synchronized
    fun probeDue(): Boolean = breakerOpen && clock.monoMs() >= nextProbeAtMs

    @Synchronized
    fun takeProbe(): Boolean {
        if (!breakerOpen) return true
        if (clock.monoMs() < nextProbeAtMs) return false
        nextProbeAtMs = clock.monoMs() + PROBE_EVERY_MS
        return true
    }

    @Synchronized
    fun successRate(): Double = if (window.isEmpty()) 1.0 else window.count { it }.toDouble() / window.size

    @Synchronized
    fun score(): Double {
        val failPenalty = 1 + (1 - successRate()) * 4
        val lagPenalty = if (headLag > LAG_LIMIT) 10.0 else 1.0 + headLag / 10.0
        return rankLatencyMs * failPenalty * lagPenalty
    }

    @Synchronized
    fun hedgeAfterMs(): Long {
        val p90 = if (latencies.isEmpty()) rankLatencyMs.toLong() else latencies.sorted()[((latencies.size - 1) * 0.9).toInt()]
        return p90.coerceIn(300, 1_500)
    }

    @Synchronized
    fun onSuccess(latencyMs: Long, slowSample: Boolean = true) {
        if (!grace.active()) {
            rankLatencyMs = rankLatencyMs * 0.7 + latencyMs * 0.3
            if (slowSample) {
                countedEwma = countedEwma?.let { it * 0.7 + latencyMs * 0.3 } ?: latencyMs.toDouble()
                this.latencyMs = countedEwma!!.toLong()
                slowRule.record(latencyMs)
            }
        }
        gate.success()
        push(true)
        latencies.addLast(latencyMs)
        if (latencies.size > 20) latencies.removeFirst()
        failuresInRow = 0
        lastOkAtMs = clock.nowMs()
        lastCallFailed = false
    }

    @Synchronized
    fun onFailure(description: String, breaker: Boolean = true) {
        if (breaker) {
            gate.failure()
            failuresInRow++
            if (failuresInRow == BREAKER_FAILURES) nextProbeAtMs = clock.monoMs() + PROBE_EVERY_MS
        }
        push(false)
        lastError = description
        lastErrorAtMs = clock.nowMs()
        lastCallFailed = true
    }

    @Synchronized
    fun onRefused(description: String) {
        onFailure(description, breaker = true)
        gate.refuse()
    }

    @Synchronized
    fun noteHeadLag(lag: Long) {
        headLag = lag
        if (lag > LAG_LIMIT) push(false)
    }

    @Synchronized
    fun reset() {
        failuresInRow = 0
        nextProbeAtMs = 0L
        lastCallFailed = false
        gate.reset()
    }

    inline fun <T> attempt(block: () -> T): T {
        gate.begin()
        try {
            return block()
        } finally {
            gate.end()
        }
    }

    private fun push(ok: Boolean) {
        window.addLast(ok)
        if (window.size > 20) window.removeFirst()
    }

    companion object {
        const val LAG_LIMIT = 20L
        const val BREAKER_FAILURES = 5
        const val PROBE_EVERY_MS = 30_000L

        const val RANK_PRIOR_MS = 300.0
    }
}
