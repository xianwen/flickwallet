package app.flickwallet.data.net

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.rpc.Backoff

class HostLimiter(
    val host: String,
    val caps: HostCaps = HostCaps(),
    internal val clock: Clock = Clock.System,
    private val slots: RequestSlots = RequestSlots(Int.MAX_VALUE),
    private val elapsedHolds: Boolean = false,
) {
    enum class Priority { FOREGROUND, BACKGROUND }

    enum class Hold { RATE_LIMIT, REFUSED }

    private val ratePerSecond = caps.ratePerSecond
    private val burst = caps.burst
    private val pauseMs = caps.pauseMs
    private val window = caps.window

    private val methods: Map<String, HostLimiter> = caps.methods.mapValues { (m, c) ->
        require(c.pauseMs == 0L && c.methods.isEmpty()) { "a method cap has a budget and a window only" }
        HostLimiter("$host $m", c, clock)
    }

    @Volatile private var holdUntilMs = 0L
    @Volatile private var holdDeadline: Long? = null
    @Volatile private var holdCause = Hold.RATE_LIMIT
    private val refusals = Backoff(STEPS_MS)
    private var tokens = burst.toDouble()

    private var tokensAt: Long? = null
    private val paceLock = Mutex()
    @Volatile private var lastSentMono: Long? = null

    val holdUntil: Long get() = holdUntilMs

    val holdWhy: Hold? get() = if (holdLeftMs() > 0) holdCause else null

    fun hold(untilMs: Long, why: Hold = Hold.RATE_LIMIT) {
        synchronized(this) {
            if (!elapsedHolds) {
                if (untilMs > holdUntilMs) {
                    holdUntilMs = untilMs
                    holdCause = why
                }
                return
            }
            installHold((untilMs - clock.nowMs()).coerceAtLeast(0), untilMs, why)
        }
    }

    internal fun holdFor(ms: Long, why: Hold = Hold.RATE_LIMIT) {
        val until = clock.nowMs() + ms
        if (elapsedHolds) synchronized(this) { installHold(ms.coerceAtLeast(0), until, why) } else hold(until, why)
    }

    private fun installHold(duration: Long, untilMs: Long, why: Hold) {
        val now = clock.elapsedMs()
        val deadline = now + minOf(duration, Long.MAX_VALUE - now)
        if (deadline > (holdDeadline ?: Long.MIN_VALUE)) {
            holdDeadline = deadline
            holdUntilMs = untilMs
            holdCause = why
        }
    }

    fun refused(): Long {
        val ms = synchronized(refusals) { refusals.next() }
        holdFor(ms, Hold.REFUSED)
        return ms
    }

    fun answered() = synchronized(refusals) { refusals.reset() }

    fun waitLeftMs(): Long = maxOf(holdLeftMs(), synchronized(this) { windowWaitMs() })

    private fun holdLeftMs() = if (elapsedHolds) {
        holdDeadline?.let { (it - clock.elapsedMs()).coerceAtLeast(0) } ?: 0L
    } else (holdUntilMs - clock.nowMs()).coerceAtLeast(0)

    internal fun windowRefusal(t: Long = clock.monoMs()): NetFailure.RateLimited? = synchronized(this) { windowWaitMs(1, t) }.takeIf { it > 0 }?.let { NetFailure.RateLimited(it) }

    suspend fun awaitHold(maxWaitMs: Long): Boolean {
        val left = waitLeftMs()
        if (left == 0L) return true
        if (left > maxWaitMs) return false
        delay(left)
        return true
    }

    private val sentInWindow = ArrayDeque<Long>()

    private fun windowWaitMs(n: Int = 1, t: Long = clock.monoMs()): Long {
        val w = window ?: return 0
        while (sentInWindow.isNotEmpty() && sentInWindow.first() <= t - w.ms) sentInWindow.removeFirst()
        if (n > w.max) return w.ms
        val over = sentInWindow.size + n - w.max
        return if (over <= 0) 0 else (sentInWindow[over - 1] + w.ms - t).coerceAtLeast(1)
    }

    fun takeWindow(calls: List<String>): Long? = synchronized(this) {
        val perMethod = calls.groupingBy { it }.eachCount().mapNotNull { (m, n) -> methods[m]?.let { it to n } }
        val wait = maxOf(windowWaitMs(calls.size), perMethod.maxOfOrNull { (l, n) -> synchronized(l) { l.windowWaitMs(n) } } ?: 0)
        if (wait > 0) return@synchronized wait
        window?.let { repeat(calls.size) { sentInWindow.addLast(clock.monoMs()) } }
        perMethod.forEach { (l, n) -> synchronized(l) { l.window?.let { repeat(n) { l.sentInWindow.addLast(clock.monoMs()) } } } }
        null
    }

    fun hasBudget(): Boolean = synchronized(this) {
        val t = clock.monoMs()
        refill(t) >= 1.0 && windowWaitMs(1, t) == 0L
    }

    private fun refill(t: Long): Double {
        if (ratePerSecond <= 0) return Double.MAX_VALUE
        val last = tokensAt ?: t
        if (t > last) tokens = minOf(burst.toDouble(), tokens + (t - last) * ratePerSecond / 1000.0)
        tokensAt = maxOf(t, last)
        return tokens
    }

    internal fun takeToken(t: Long = clock.monoMs()): Long? = synchronized(this) {
        val full = windowWaitMs(1, t)
        if (full > 0) return@synchronized full
        if (refill(t) >= 1.0) {
            if (ratePerSecond > 0) tokens -= 1.0
            if (window != null) sentInWindow.addLast(clock.monoMs())
            null
        } else {
            kotlin.math.ceil((1.0 - tokens) * 1000.0 / ratePerSecond).toLong().coerceAtLeast(1)
        }
    }

    internal fun tokenWaitMs(t: Long = clock.monoMs()): Long = synchronized(this) {
        val bucket = if (refill(t) >= 1.0) 0 else kotlin.math.ceil((1.0 - tokens) * 1000.0 / ratePerSecond).toLong().coerceAtLeast(1)
        maxOf(bucket, windowWaitMs(1, t))
    }

    suspend fun token() {
        while (true) {
            windowRefusal()?.let { throw it }
            delay(takeToken() ?: return)
        }
    }

    suspend fun pace() {
        if (pauseMs <= 0) return
        paceLock.withLock {
            lastSentMono?.let { last ->
                val left = last + pauseMs - clock.monoMs()
                if (left > 0) delay(left)
            }
            lastSentMono = clock.monoMs()
        }
    }

    private fun held(): NetFailure.RateLimited? = waitLeftMs().takeIf { it > 0 }?.let { NetFailure.RateLimited(it) }

    suspend fun <T> pass(foreground: () -> Boolean, method: String? = null, block: suspend () -> T): T {
        held()?.let { throw it }
        method?.let { methods[it] }?.token()
        slots.acquire(this, foreground)
        try {
            pace()
            holdLeftMs().takeIf { it > 0 }?.let { throw NetFailure.RateLimited(it) }
            return block()
        } finally {
            slots.release()
        }
    }

    suspend fun <T> pass(priority: Priority, block: suspend () -> T): T = pass({ priority == Priority.FOREGROUND }, block = block)

    companion object {
        val STEPS_MS = longArrayOf(2_000, 5_000, 15_000, 60_000, 300_000)
    }
}

class RequestSlots(val permits: Int) {
    private class Waiter(val limiter: HostLimiter, val foreground: () -> Boolean) {
        var signal = CompletableDeferred<Unit>()
    }

    private class Pass {
        private val nows = HashMap<Clock, Long>()
        private val waits = HashMap<HostLimiter, Long>()
        fun now(l: HostLimiter): Long = nows.getOrPut(l.clock) { l.clock.monoMs() }
        fun waitMs(l: HostLimiter): Long = waits.getOrPut(l) { l.tokenWaitMs(now(l)) }
    }

    private val lock = Any()
    private var inFlight = 0
    private val waiting = ArrayList<Waiter>()

    val inFlightNow: Int get() = synchronized(lock) { inFlight }

    private fun next(pass: Pass): Waiter? {
        val ready = waiting.filter { pass.waitMs(it.limiter) == 0L }
        return ready.firstOrNull { it.foreground() } ?: ready.firstOrNull()
    }

    internal suspend fun acquire(limiter: HostLimiter, foreground: () -> Boolean) {
        val w = synchronized(lock) { Waiter(limiter, foreground).also { waiting += it } }
        try {
            while (true) {
                val waitMs: Long? = synchronized(lock) {
                    val pass = Pass()
                    limiter.windowRefusal(pass.now(limiter))?.let { throw it }
                    val next = next(pass)
                    if (inFlight < permits && next === w) {
                        if (limiter.takeToken(pass.now(limiter)) == null) {
                            waiting.remove(w)
                            inFlight++
                            wakeAll()
                            return
                        }
                        return@synchronized AGAIN
                    }
                    w.signal = CompletableDeferred()
                    when {
                        inFlight >= permits -> null
                        next != null -> {
                            next.signal.complete(Unit)
                            pass.waitMs(limiter).takeIf { it > 0 }
                        }
                        else -> pass.waitMs(limiter)
                    }
                }
                when (waitMs) {
                    AGAIN -> continue
                    null -> w.signal.await()
                    else -> withTimeoutOrNull(waitMs) { w.signal.await() }
                }
            }
        } catch (e: Throwable) {
            synchronized(lock) {
                waiting.remove(w)
                wakeAll()
            }
            throw e
        }
    }

    internal fun release() = synchronized(lock) {
        inFlight--
        wakeAll()
    }

    private fun wakeAll() = waiting.forEach { it.signal.complete(Unit) }

    private companion object {
        const val AGAIN = -1L
    }
}
