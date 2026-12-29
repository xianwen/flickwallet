package app.flickwallet.testclock

import java.util.concurrent.BlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeoutException
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope

const val HANG_MS = 60_000L

private fun hung(what: String, detail: String = "", threads: Boolean = false, cause: Throwable? = null): Nothing {
    val lines = listOfNotNull("$what did not happen within the ${HANG_MS / 1_000} s hang guard",
        detail.takeIf { it.isNotEmpty() }, if (threads) threadDump() else null)
    throw AssertionError(lines.joinToString("\n"), cause)
}

fun CountDownLatch.awaitOrFail(what: String) {
    if (!await(HANG_MS, MILLISECONDS)) hung(what)
}

fun Semaphore.acquireOrFail(what: String, permits: Int = 1) {
    if (!tryAcquire(permits, HANG_MS, MILLISECONDS)) hung(what)
}

fun <T> Future<T>.getOrFail(what: String): T =
    try {
        get(HANG_MS, MILLISECONDS)
    } catch (e: TimeoutException) {
        hung(what, cause = e)
    }

fun <T : Any> BlockingQueue<T>.takeOrFail(what: String): T = poll(HANG_MS, MILLISECONDS) ?: hung(what)

fun Thread.joinOrFail(what: String) {
    join(HANG_MS)
    if (isAlive) hung(what, threads = true)
}

fun awaitCondition(what: String, step: () -> Unit = {}, detail: () -> String = { "" }, done: () -> Boolean) {
    val end = System.nanoTime() + HANG_MS * 1_000_000
    while (true) {
        step()
        if (done()) return
        if (System.nanoTime() - end > 0) hung(what, detail())
        LockSupport.parkNanos(1_000_000)
    }
}

suspend fun awaitTrue(what: String, detail: () -> String = { "" }, done: suspend () -> Boolean) {
    val end = System.nanoTime() + HANG_MS * 1_000_000
    while (true) {
        if (done()) return
        if (System.nanoTime() - end > 0) hung(what, detail())
        kotlinx.coroutines.yield()
        LockSupport.parkNanos(1_000_000)
    }
}

suspend fun <T> handoff(
    what: String,
    threads: Boolean = false,
    detail: () -> String = { "" },
    block: suspend CoroutineScope.() -> T,
): T = coroutineScope {
    val hang = Hang()
    val guard = watchdog.schedule(Runnable { cancel(hang) }, HANG_MS, MILLISECONDS)
    try {
        block()
    } catch (e: CancellationException) {
        if (generateSequence<Throwable>(e) { it.cause }.any { it === hang }) hung(what, detail(), threads, e)
        throw e
    } finally {
        guard.cancel(false)
    }
}

private class Hang : CancellationException("hang guard")

private val watchdog = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "test-hang-guard").apply { isDaemon = true } }

fun threadDump(): String = Thread.getAllStackTraces().entries.sortedBy { it.key.name }.joinToString("\n") { (t, stack) ->
    "\"${t.name}\" ${t.state}" + stack.joinToString("") { "\n    at $it" }
}
