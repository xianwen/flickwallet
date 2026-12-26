package app.flickwallet.data.sync

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withContext
import app.flickwallet.sync.PairedMailbox
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import app.flickwallet.time.Clock

import app.flickwallet.sync.provider.DispatchWindow
class BatchMailbox internal constructor(private val clock: Clock, private val driver: WorkDriver, scope: kotlinx.coroutines.CoroutineScope) {
    val lifetime = BatchLifetime(scope, this, driver)
    private val requests = AtomicLong()

    private class Round(val includesPages: Boolean) {
        val done = CompletableDeferred<Unit>()
    }

    @Volatile private var running: Round? = null
    @Volatile private var lastEnd = Long.MIN_VALUE / 2
    @Volatile var members: List<SyncWallet> = emptyList()
        private set
    @Volatile var selected: Long? = null
        private set

    fun reconcile(list: List<SyncWallet>, retire: (Set<Long>) -> Unit, retain: (Set<Long>) -> Unit): Boolean {
        val before = members
        val changed = list.map { it.address.lowercase() } != before.map { it.address.lowercase() }
        val gone = before.filter { old -> list.none { it.id == old.id && it.address.equals(old.address, true) } }
            .map { it.id }.toSet()
        if (gone.isNotEmpty()) retire(gone)
        retain(list.map { it.id }.toSet() - gone)
        members = list.toList()
        return changed
    }

    fun select(id: Long?) { selected = id }
    fun first(): SyncWallet? = members.firstOrNull { it.id == selected } ?: members.firstOrNull()

    suspend fun <T> pulled(id: Long, read: suspend () -> T): T {
        val target = members.firstOrNull { it.id == id } ?: return read()
        return withContext(PairedMailbox.Pull(target.id, target.address)) { read() }
    }

    suspend fun <T> round(includesPages: Boolean, afterSuccess: () -> Unit, read: suspend (List<SyncWallet>) -> T): T {
        val all = members
        val pull = coroutineContext[PairedMailbox.Pull]
        check(pull == null || all.any { it.id == pull.id && it.address == pull.address })
        val order = PairedMailbox.Order.current(all, selected, pull?.id, PairedMailbox.Kind.BALANCE) { it.id }
        val mine = Round(includesPages)
        running = mine
        try {
            val result = read(order)
            lastEnd = clock.monoMs()
            afterSuccess()
            return result
        } finally {
            mine.done.complete(Unit)
            if (running === mine) running = null
        }
    }

    suspend fun background(cost: () -> Int, pages: suspend () -> Unit, read: suspend (Long) -> Unit) {
        if (members.isEmpty()) return
        val asked = clock.monoMs()
        running?.let { round ->
            round.done.await()
            if (!round.includesPages) pages()
            return
        }
        queue(JobSpec(JobKey(ROUND_ALL), Priority.BACKGROUND, cost(), runsWhilePaused = true)) { read(asked) }
    }

    fun covered(asked: Long?) = asked != null && lastEnd >= asked

    private suspend fun <T> queue(spec: JobSpec, body: suspend () -> T): T {
        driver.start()
        @Suppress("UNCHECKED_CAST")
        return driver.submit(spec) { body() }.await() as T
    }

    suspend fun <T> immediate(cost: Int, body: suspend () -> T) =
        queue(JobSpec(JobKey("user", requests.incrementAndGet().toString()), Priority.USER, cost), body)
    suspend fun <T> delivery(hash: String, body: suspend () -> T) =
        queue(JobSpec(JobKey("broadcast", hash), Priority.USER, 2), body)
    suspend fun <T> page(id: Long, first: Boolean, fromJob: Boolean, body: suspend () -> T) =
        queue(JobSpec(JobKey("history", id.toString()), if (first) Priority.NEIGHBOUR else Priority.BACKFILL,
            HISTORY_COST, runsWhilePaused = fromJob)) {
                if (first) body() else withContext(DispatchWindow.Archive) { body() }
            }
    suspend fun <T> fees(body: suspend () -> T) = queue(JobSpec(JobKey("fees"), Priority.BACKGROUND, 1), body)
    suspend fun <T> senders(id: Long, cost: Int, body: suspend () -> T) =
        queue(JobSpec(JobKey("senders", id.toString()), Priority.BACKGROUND, cost), body)
    suspend fun <T> pull(cost: Int, body: suspend (List<SyncWallet>) -> T): T {
        val pull = coroutineContext[PairedMailbox.Pull]
        val key = if (pull == null) JobKey(ROUND_REFRESH) else JobKey(ROUND_REFRESH, requests.incrementAndGet().toString())
        return queue(JobSpec(key, if (pull == null) Priority.VISIBLE else Priority.USER, cost)) {
            if (pull == null) body(members) else withContext(pull) { body(members) }
        }
    }
    suspend fun <T> repair(id: Long, cost: Int, body: suspend () -> T) =
        queue(JobSpec(JobKey("backfill", id.toString()), Priority.BACKGROUND, cost), body)
    suspend fun <T> times(count: Int, due: Long?, body: suspend () -> T) =
        queue(JobSpec(JobKey(BLOCK_TIMES), Priority.VISIBLE, count, dueAtMs = due), body)
    suspend fun <T> head(number: Long, body: suspend () -> T) =
        queue(JobSpec(JobKey("head", number.toString()), Priority.VISIBLE, 1), body)
    suspend fun <T> gap(body: suspend () -> T) =
        queue(JobSpec(JobKey("logs"), Priority.VISIBLE, 3), body)
    suspend fun <T> poll(cost: Int, body: suspend () -> T) =
        queue(JobSpec(JobKey("poll"), Priority.VISIBLE, cost), body)
    suspend fun <T> joinedPages(body: suspend () -> T) =
        queue(JobSpec(JobKey("logs"), Priority.BACKGROUND, 3, runsWhilePaused = true), body)
    suspend fun <T> periodic(cost: Int, body: suspend () -> T) =
        queue(JobSpec(JobKey(ROUND_ALL), Priority.BACKGROUND, cost), body)

    companion object {
        const val ROUND_ALL = "round:all"
        const val ROUND_REFRESH = "round:refresh"
        const val BLOCK_TIMES = "blocktimes"
        const val SKIP_REFRESH_MS = 30_000L
        const val HISTORY_COST = 4
    }
}
