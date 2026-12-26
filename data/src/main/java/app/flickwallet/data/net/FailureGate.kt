package app.flickwallet.data.net

import app.flickwallet.data.rpc.Clock

class ResumeGrace(val mono: () -> Long = { Clock.System.monoMs() }, private val lengthMs: Long = GRACE_MS) {
    @Volatile private var untilMs = Long.MIN_VALUE

    @Volatile var epoch = 0L
        private set

    fun start() {
        val end = mono() + lengthMs
        synchronized(this) {
            untilMs = if (untilMs == Long.MAX_VALUE) end else maxOf(untilMs, end)
            epoch++
        }
    }

    fun pause() {
        synchronized(this) { untilMs = Long.MAX_VALUE }
    }

    fun active(): Boolean = mono() < untilMs

    fun resetForTest() {
        synchronized(this) { untilMs = Long.MIN_VALUE }
    }

    companion object {
        const val GRACE_MS = 30_000L

        val shared = ResumeGrace()
    }
}

class FailureGate(private val grace: ResumeGrace = ResumeGrace.shared, private val mono: () -> Long = grace.mono) {
    private var streak = 0
    private var firstAtMs = 0L
    private var inFlight = 0
    private var epoch = grace.epoch
    private var latched: Long? = null
    private var refused = false

    @get:Synchronized
    val down: Boolean get() = refused || latched == grace.epoch

    @Synchronized
    fun begin() {
        inFlight++
    }

    @Synchronized
    fun end(): Boolean {
        if (inFlight > 0) inFlight--
        return settle()
    }

    @Synchronized
    fun success() = reset()

    @Synchronized
    fun failure(): Boolean {
        if (grace.active()) return false
        if (epoch != grace.epoch) {
            epoch = grace.epoch
            streak = 0
        }
        if (streak == 0) firstAtMs = mono()
        streak++
        if (inFlight == 0) settle()
        return true
    }

    @Synchronized
    fun refuse() {
        streak = maxOf(streak, THRESHOLD)
        refused = true
    }

    @Synchronized
    fun reset() {
        streak = 0
        latched = null
        refused = false
    }

    private fun settle(): Boolean {
        if (down || streak < THRESHOLD || inFlight > 0 || epoch != grace.epoch) return false
        if (mono() - firstAtMs < SPAN_MS) return false
        latched = epoch
        return true
    }

    companion object {
        const val THRESHOLD = 3

        const val SPAN_MS = 5_000L
    }
}
