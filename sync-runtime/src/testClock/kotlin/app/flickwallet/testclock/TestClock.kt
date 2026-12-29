package app.flickwallet.testclock

import app.flickwallet.data.rpc.Clock
import java.util.PriorityQueue
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope

@OptIn(ExperimentalCoroutinesApi::class)
class TestClock(
    private val wallStart: Long = WALL_START,
    val scheduler: TestCoroutineScheduler = TestCoroutineScheduler(),
) : Clock {
    @Volatile private var wallShift = 0L
    @Volatile private var slept = 0L

    private fun t(): Long = scheduler.currentTime

    override fun nowMs(): Long = wallStart + wallShift + slept + t()
    override fun monoMs(): Long = wallStart + t()
    override fun elapsedMs(): Long = wallStart + t() + slept

    var ms: Long
        get() = nowMs()
        set(value) {
            val by = value - nowMs()
            if (by >= 0) advance(by) else shiftWall(by)
        }

    fun advance(ms: Long) {
        require(ms >= 0) { "time only moves forward: $ms" }
        val target = t() + ms
        while (true) {
            val next = synchronized(timers) {
                timers.peek()?.takeIf { it.at <= target }?.also { timers.poll() }
            } ?: break
            if (next.disposed) continue
            moveTo(next.at)
            next.run()
            clockDispatcher?.drain()
        }
        moveTo(target)
        clockDispatcher?.drain()
    }

    fun settle() = advance(0)

    private fun moveTo(time: Long) {
        if (time > t()) scheduler.advanceTimeBy(time - t())
        scheduler.runCurrent()
    }

    private class Timer(val at: Long, val seq: Long, val run: () -> Unit) : DisposableHandle {
        @Volatile var disposed = false
        override fun dispose() { disposed = true }
    }

    private val timers = PriorityQueue<Timer>(compareBy<Timer>({ it.at }, { it.seq }))
    private var seq = 0L

    internal fun schedule(delayMs: Long, run: () -> Unit): DisposableHandle =
        synchronized(timers) { Timer(t() + delayMs, seq++, run).also { timers.add(it) } }

    fun pendingTimers(): Int = synchronized(timers) { timers.count { !it.disposed } }

    @Volatile private var clockDispatcher: ClockDispatcher? = null

    val dispatcher: ClockDispatcher
        get() = clockDispatcher ?: synchronized(this) {
            clockDispatcher ?: ClockDispatcher(this, "test-clock").also { clockDispatcher = it }
        }

    fun shiftWall(ms: Long) {
        wallShift += ms
    }

    fun setWall(ms: Long) {
        wallShift += ms - nowMs()
    }

    fun sleepDevice(ms: Long) {
        require(ms >= 0) { "time only moves forward: $ms" }
        slept += ms
    }

    companion object {
        const val WALL_START = 1_700_000_000_000L
    }
}

fun TestScope.testClock(wallStart: Long = TestClock.WALL_START): TestClock = TestClock(wallStart, testScheduler)
