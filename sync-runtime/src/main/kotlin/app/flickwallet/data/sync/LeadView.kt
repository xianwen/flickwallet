package app.flickwallet.data.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class LeadView private constructor(val walletId: Long) {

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

        fun inFlight(id: Long) = synchronized(flights) { id in flights }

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
