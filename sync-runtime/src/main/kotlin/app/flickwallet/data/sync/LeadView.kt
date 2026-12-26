package app.flickwallet.data.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

import app.flickwallet.time.Clock
class LeadView private constructor(val walletId: Long) {
    internal var selected: (() -> Boolean)? = null
        private set
    internal var afterPull = false
        private set

    class Answer<T> private constructor() {
        private val value = CompletableDeferred<T>()
        internal companion object {
            @JvmSynthetic fun <T> open() = Answer<T>()
        }
        @JvmSynthetic internal fun send(result: T) = value.complete(result)
        val isCompleted get() = value.isCompleted
        suspend fun await(): T = value.await()
    }

    val lead = Answer.open<Long?>()
    val done = Answer.open<Throwable?>()

    @JvmSynthetic internal fun report(id: Long, at: Long?) {
        check(id == walletId)
        check(lead.send(at))
    }

    class Mailbox<T : Any>(private val scope: CoroutineScope) {
        private val taps = mutableMapOf<Long, T>()
        private val reserved = mutableMapOf<Long, CompletableDeferred<Unit>>()
        private val flights = HashMap<Long, LeadView>()
        private val running = MutableStateFlow<Set<Long>>(emptySet())
        val active = running.asStateFlow()

        @Synchronized fun accept(id: Long, issue: () -> T): T? {
            if (id in taps || !scope.isActive) return null
            return issue().also {
                taps[id] = it
                reserved[id] = CompletableDeferred()
            }
        }

        @Synchronized fun owns(id: Long, tap: T) = taps[id] === tap
        @Synchronized fun forget(id: Long) {
            taps.remove(id)
            reserved.remove(id)?.complete(Unit)
        }

        @Synchronized fun swipe(id: Long, current: () -> Boolean, read: suspend (LeadView) -> Unit) {
            if (id in reserved) return
            val ahead = reserved.values.toList()
            automatic(id) { lead ->
                ahead.forEach { it.await() }
                val eligible = { current() && synchronized(this) { id !in reserved } }
                lead.selected = eligible
                lead.afterPull = ahead.isNotEmpty()
                if (eligible()) read(lead)
            }
        }
        fun inFlight(id: Long) = synchronized(flights) { id in flights }
        fun due(id: Long?, eligible: (Long) -> Boolean) = id != null && !inFlight(id) && eligible(id)

        private val shown = mutableMapOf<Long, kotlinx.coroutines.Job>()

        @Synchronized fun show(id: Long, clock: Clock, last: () -> Long?,
            member: () -> Boolean, recent: suspend () -> Unit, read: suspend (LeadView) -> Unit) {
            shown.remove(id)?.cancel()
            val task = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                launch { if (member()) recent() }
                val previous = last()
                val age = previous?.let { clock.nowMs() - it }
                if (age != null && age in 0 until BatchMailbox.SKIP_REFRESH_MS)
                    kotlinx.coroutines.delay(BatchMailbox.SKIP_REFRESH_MS - age)
                while (member() && last() == previous) {
                    val (flight, started) = automatic(id) { if (member()) read(it) }
                    if (started) break
                    flight.done.await()
                }
            }
            shown[id] = task
            task.invokeOnCompletion { synchronized(this) { shown.remove(id, task) } }
            task.start()
        }

        fun automatic(id: Long, read: suspend (LeadView) -> Unit): Pair<LeadView, Boolean> {
            val f = synchronized(flights) {
                flights[id]?.let { return it to false }
                LeadView(id).also { flights[id] = it; running.value = flights.keys.toSet() }
            }
            var error: Throwable? = null
            scope.launch {
                try {
                    read(f)
                } catch (e: CancellationException) {
                    error = e
                    throw e
                } catch (e: Throwable) {
                    error = e
                }
            }.invokeOnCompletion { cause ->
                f.lead.send(null)
                synchronized(flights) {
                    if (flights[id] === f) {
                        flights.remove(id)
                        running.value = flights.keys.toSet()
                    }
                }
                f.done.send(error ?: cause)
            }
            return f to true
        }

        suspend fun registered(id: Long, tap: T, read: suspend (LeadView) -> Unit): Pair<LeadView, Boolean>? {
            while (owns(id, tap)) {
                val (f, started) = automatic(id) { lead ->
                    try {
                        read(lead)
                    } finally {
                        synchronized(this) {
                            if (owns(id, tap)) reserved.remove(id)?.complete(Unit)
                        }
                    }
                }
                if (started) return f to true
                f.done.await()
            }
            return null
        }
    }
}
