package app.flickwallet.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import app.flickwallet.time.Clock
import app.flickwallet.time.Outstanding
import app.flickwallet.time.Deadline

abstract class SessionDrain(
    private val parent: Job,
    private val clock: Clock,
    private val io: CoroutineScope,
    private val boundMs: Long,
) {
    protected abstract suspend fun <T> lease(name: String, block: suspend () -> T): T
    protected abstract fun stopAdmission()
    protected abstract fun stop()
    protected abstract suspend fun awaitIdle()
    protected abstract fun outstandingLeases(): List<String>
    protected abstract suspend fun awaitDrained()
    protected abstract fun closePhysical()
    protected abstract fun onDeferred(owners: Outstanding)
    protected abstract fun onFailure(failure: Throwable)


    private val started = java.util.concurrent.atomic.AtomicBoolean()
    private val report = CompletableDeferred<Outstanding?>()
    val reported = Observation(report)
    private val finished = CompletableDeferred<Unit>()
    val closed = Observation(finished)

    class Observation<T> internal constructor(private val finished: kotlinx.coroutines.Deferred<T>) {
        val isCompleted get() = finished.isCompleted
        suspend fun await() = finished.await()
    }

    private val operations = CoroutineScope(io.coroutineContext + parent)

    suspend fun <T> operation(name: String, block: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        val task = operations.async(CoroutineName(name)) {
            lease(name, block)
        }
        return try { task.await() } finally { task.cancel() }
    }

    fun beginClose() {
        if (started.compareAndSet(false, true)) {
            val deadline = Deadline.start(clock, boundMs)
            stopAdmission()
            parent.cancel()
            val stopFailure = runCatching { stop() }.exceptionOrNull()
            io.launch {
                while (!finished.isCompleted) {
                    val left = deadline.remainingMs()
                    if (left <= 0) break
                    withTimeoutOrNull(minOf(left, 250L)) { finished.join() }
                }
                if (!finished.isCompleted) {
                    val children = parent.children.map { "job#${System.identityHashCode(it)}" }.toList()
                    val owners = Outstanding(children, outstandingLeases(), deadline.elapsedMs())
                    if (report.complete(owners)) onDeferred(owners)
                }
            }
            io.launch {
                try {
                    parent.join()
                    val failure = runCatching { awaitIdle() }.exceptionOrNull() ?: stopFailure
                    awaitDrained()
                    closePhysical()
                    finished.complete(Unit)
                    if (failure == null) report.complete(null)
                    else report.completeExceptionally(failure)
                } catch (e: Throwable) {
                    finished.completeExceptionally(e)
                    report.completeExceptionally(e)
                    onFailure(e)
                }
            }
        }
    }
}
