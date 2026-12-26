package app.flickwallet.core.security

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

interface LimiterClock {
    fun elapsedMs(): Long

    fun bootCount(): Int
}

class PinLimiter(val file: File, private val clock: LimiterClock, private val io: DurableIo = DurableIo.Default) {
    sealed interface Gate {
        data object Open : Gate

        data class Wait(val msLeft: Long) : Gate
    }

    sealed interface Attempt<out T> {
        data class Ok<T>(val value: T, val wrongBefore: Int) : Attempt<T>

        data class Wrong(val count: Int, val waitMs: Long) : Attempt<Nothing>

        data class Waiting(val msLeft: Long) : Attempt<Nothing>

        data object StorageFailed : Attempt<Nothing>

        data object NotTried : Attempt<Nothing>
    }

    class NotTried : RuntimeException("no PIN was checked")

    private data class State(val count: Int, val waitMs: Long, val start: Long, val boot: Int) {
        fun encode() = "1 $count $waitMs $start $boot\n".toByteArray()
    }

    private val lock: Any = LOCKS.computeIfAbsent(file.absolutePath) { Any() }

    val count: Int get() = synchronized(lock) { load().count }

    fun gate(): Gate = synchronized(lock) {
        val left = msLeft(load())
        if (left > 0) Gate.Wait(left) else Gate.Open
    }

    fun <T : Any> attempt(check: () -> T?): Attempt<T> = synchronized(lock) {
        val st = load()
        msLeft(st).let { if (it > 0) return Attempt.Waiting(it) }
        val n = st.count + 1
        val next = State(n, waitAfter(n), clock.elapsedMs(), clock.bootCount())
        try {
            io.write(file, next.encode())
        } catch (_: IOException) {
            return Attempt.StorageFailed
        }
        val v = try {
            check()
        } catch (_: NotTried) {
            runCatching { io.write(file, st.encode()) }
            return Attempt.NotTried
        } ?: return Attempt.Wrong(n, next.waitMs)
        runCatching { io.write(file, State(0, 0, clock.elapsedMs(), clock.bootCount()).encode()) }
        Attempt.Ok(v, st.count)
    }

    fun reset(): Boolean = synchronized(lock) {
        try {
            io.write(file, State(0, 0, clock.elapsedMs(), clock.bootCount()).encode())
            true
        } catch (_: IOException) {
            false
        }
    }

    internal fun snapshot(): ByteArray = synchronized(lock) { load().encode() }

    private fun msLeft(st: State): Long {
        if (st.waitMs <= 0) return 0
        return (st.waitMs - (clock.elapsedMs() - st.start)).coerceAtLeast(0)
    }

    private fun load(): State {
        val now = clock.elapsedMs()
        val boot = clock.bootCount()
        val st = parse(runCatching { io.read(file) }.getOrNull())
            ?: State(DAY_STEP, waitAfter(DAY_STEP), now, boot).also { save(it) }
        if (st.waitMs > 0 && (st.boot != boot || now < st.start)) {
            return st.copy(start = now, boot = boot).also { save(it) }
        }
        return st
    }

    private fun save(st: State) {
        runCatching { io.write(file, st.encode()) }
    }

    private fun parse(bytes: ByteArray?): State? {
        val p = bytes?.toString(Charsets.US_ASCII)?.trim()?.split(' ') ?: return null
        if (p.size != 5 || p[0] != "1") return null
        val count = p[1].toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val waitMs = p[2].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val start = p[3].toLongOrNull() ?: return null
        val boot = p[4].toIntOrNull() ?: return null
        return State(count, maxOf(waitMs, waitAfter(count)), start, boot)
    }

    companion object {
        const val FREE = 5
        private const val MIN = 60_000L
        private val WAITS = longArrayOf(MIN, 5 * MIN, 15 * MIN, 60 * MIN, 180 * MIN, 480 * MIN)
        private const val DAY = 24 * 60 * MIN

        private const val DAY_STEP = FREE + 6

        private val LOCKS = ConcurrentHashMap<String, Any>()

        fun waitAfter(count: Int): Long = when {
            count < FREE -> 0
            count - FREE < WAITS.size -> WAITS[count - FREE]
            else -> DAY
        }
    }
}
