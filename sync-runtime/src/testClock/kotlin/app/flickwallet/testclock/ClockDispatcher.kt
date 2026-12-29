package app.flickwallet.testclock

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob

@OptIn(InternalCoroutinesApi::class)
class ClockDispatcher internal constructor(private val clock: TestClock, name: String) : CoroutineDispatcher(), Delay {
    private val threads = AtomicInteger()
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "$name-${threads.incrementAndGet()}").apply { isDaemon = true }
    }
    private val running = AtomicInteger()
    private val inTask = ThreadLocal.withInitial { false }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        running.incrementAndGet()
        pool.execute {
            inTask.set(true)
            try {
                block.run()
            } finally {
                inTask.set(false)
                running.decrementAndGet()
            }
        }
    }

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        if (timeMillis <= 0) return continuation.resume(Unit)
        val timer = clock.schedule(timeMillis) { continuation.resume(Unit) }
        continuation.invokeOnCancellation { timer.dispose() }
    }

    override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle =
        clock.schedule(timeMillis) { block.run() }

    internal fun drain() {
        val own = if (inTask.get()) 1 else 0
        awaitCondition("the work the clock released to finish") { running.get() == own }
    }

    override fun toString() = "ClockDispatcher($clock)"
}

fun TestClock.scope(): CoroutineScope = CoroutineScope(SupervisorJob() + dispatcher)
