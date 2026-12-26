package app.flickwallet.data.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import app.flickwallet.time.Clock

abstract class WorkDriver protected constructor(private val scope: CoroutineScope, private val clock: Clock, private val scheduler: Scheduler) {
    private class Entry(val body: suspend () -> Any?, val done: CompletableDeferred<Any?> = CompletableDeferred()) {
        var stopRequested = false
    }

    val batches by lazy { BatchMailbox(clock, this, scope) }
    private val lock = Any()
    private val entries = HashMap<Long, Entry>()
    private val jobs = HashMap<Long, Job>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var loop: Job? = null
    private val selected = MutableStateFlow(0)

    suspend fun awaitIdle() { selected.first { it == 0 } }

    fun start() {
        synchronized(lock) {
            if (loop?.isActive == true) return
            loop = scope.launch {
                while (isActive) {
                    val started = synchronized(lock) {
                        Lane.entries.mapNotNull { scheduler.next(it) }.also { jobs -> selected.update { it + jobs.size } }
                    }
                    started.forEach(::launchJob)
                    val wakeAt = synchronized(lock) { scheduler.nextWakeMs() }
                    val waitMs = wakeAt?.let { (it - clock.monoMs()).coerceAtLeast(1) }
                    if (waitMs == null) wake.receive() else withTimeoutOrNull(waitMs) { wake.receive() }
                }
            }
            loop!!.invokeOnCompletion { if (!scope.isActive) cancelAll() }
        }
    }

    fun activeKinds(): Set<String> = synchronized(lock) { (scheduler.queuedKeys() + scheduler.runningKeys()).map { it.kind }.toSet() }

    @Volatile private var lastUserAdmission: Scheduler.Admission? = null

    fun submit(spec: JobSpec, body: suspend () -> Any?): Deferred<Any?> {
        val d = synchronized(lock) {
            if (!scope.isActive) return CompletableDeferred<Any?>().apply { cancel() }
            val a = scheduler.submit(spec)
            if (spec.priority == Priority.USER && spec.intentId != null && entries.containsKey(a.id)) {
                scheduler.counters.joinedUserIntent.incrementAndGet()
            }
            if (spec.priority == Priority.USER) lastUserAdmission = a
            val entry = entries.getOrPut(a.id) { Entry(body) }
            if (spec.intentId != null) entry.done.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    val job = synchronized(lock) {
                        entry.stopRequested = true
                        if (scheduler.withdraw(a.id)) entries.remove(a.id)
                        jobs[a.id]
                    }
                    job?.cancel()
                    wake.trySend(Unit)
                }
            }
            entry.done
        }
        wake.trySend(Unit)
        return d
    }

    private fun launchJob(s: Scheduler.Started) {
        val entry = synchronized(lock) { checkNotNull(entries[s.id]) }
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            var failure: Throwable? = null
            var value: Any? = null
            val outcome = try {
                value = entry.body()
                Scheduler.Outcome.Ok
            } catch (e: CancellationException) {
                failure = e
                Scheduler.Outcome.Cancelled
            } catch (e: Throwable) {
                failure = e
                outcomeOf(e)
            }
            synchronized(lock) {
                scheduler.finish(s.id, outcome)
                entries.remove(s.id)
                jobs.remove(s.id)
            }
            when (val f = failure) {
                null -> entry.done.complete(value)
                is CancellationException -> entry.done.cancel(f)
                else -> entry.done.completeExceptionally(f)
            }
            wake.trySend(Unit)
        }
        job.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                val abandoned = synchronized(lock) {
                    if (entries.remove(s.id) == null) false else {
                        jobs.remove(s.id)
                        scheduler.finish(s.id, Scheduler.Outcome.Cancelled)
                        true
                    }
                }
                if (abandoned) {
                    entry.done.cancel(cause)
                    wake.trySend(Unit)
                }
            }
        }
        val start = synchronized(lock) {
            if (entry.stopRequested || entry.done.isCancelled) false else {
                jobs[s.id] = job
                true
            }
        }
        job.invokeOnCompletion { selected.update { it - 1 } }
        if (start) job.start() else job.cancel()
    }

    protected abstract fun outcomeOf(e: Throwable): Scheduler.Outcome

    fun onBackground() {
        synchronized(lock) {
            val before = entries.keys.filter { scheduler.isQueued(it) }.toSet()
            scheduler.onBackground()
            before.filter { !scheduler.isQueued(it) }.forEach { id -> entries.remove(id)?.done?.cancel() }
        }
    }

    fun stopShared() {
        val cancel = synchronized(lock) {
            val queued = entries.keys.filter { scheduler.isQueued(it) }.toSet()
            val ids = scheduler.pause()
            queued.filter { !scheduler.isQueued(it) }.forEach { id -> entries.remove(id)?.done?.cancel() }
            ids.mapNotNull { id ->
                entries[id]?.stopRequested = true
                jobs[id]
            }
        }
        cancel.forEach { it.cancel() }
    }

    fun cancelAll() {
        val running = synchronized(lock) {
            scheduler.dropQueued().forEach { id -> entries.remove(id)?.done?.cancel() }
            scheduler.pause()
            entries.values.toList().forEach { it.done.cancel() }
            jobs.values.toList()
        }
        running.forEach { it.cancel() }
    }

    fun resume() {
        synchronized(lock) { scheduler.resume() }
        wake.trySend(Unit)
    }

    fun onNetworkBack() {
        synchronized(lock) { scheduler.onNetworkBack() }
        wake.trySend(Unit)
    }

    val paused: Boolean get() = synchronized(lock) { scheduler.paused }
}
