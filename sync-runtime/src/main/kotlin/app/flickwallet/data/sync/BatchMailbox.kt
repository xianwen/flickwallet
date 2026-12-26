package app.flickwallet.data.sync

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withContext
import app.flickwallet.sync.PairedMailbox
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import app.flickwallet.time.Clock

import app.flickwallet.sync.provider.DispatchWindow
class BatchMailbox internal constructor(private val clock: Clock, private val driver: WorkDriver, scope: kotlinx.coroutines.CoroutineScope) {
    val lifetime = BatchLifetime(scope, this, driver)
    private val requests = AtomicLong()
    private class Swipe private constructor(val target: SyncWallet, residual: Boolean, val eligible: () -> Boolean) :
        kotlin.coroutines.AbstractCoroutineContextElement(Key) {
        val subset = if (residual) listOf(target) else null
        companion object Key : kotlin.coroutines.CoroutineContext.Key<Swipe> {
            fun bind(target: SyncWallet, residual: Boolean, eligible: () -> Boolean) = Swipe(target, residual, eligible)
        }
    }

    private val claims = linkedMapOf<Long, Swipe>()
    private var ordinary = 0

    private class Stamp(val ms: Long)
    private val checks = ConcurrentHashMap<Long, Stamp>()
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
        if (gone.isNotEmpty()) {
            retire(gone)
            gone.forEach { checks.remove(it) }
        }
        retain(list.map { it.id }.toSet() - gone)
        members = list.toList()
        return changed
    }

    fun select(id: Long?) { selected = id }
    fun reconnect(foreground: Boolean): Long? = selected?.takeIf { id -> foreground && members.any { it.id == id } }
    fun first(): SyncWallet? = members.firstOrNull { it.id == selected } ?: members.firstOrNull()
    @JvmSynthetic fun checked(ids: Collection<Long>, ms: Long) { ids.forEach { checks[it] = Stamp(ms) } }
    fun due(last: Long?) = last == null || clock.nowMs() - last !in 0 until SKIP_REFRESH_MS

    suspend fun automatic(id: Long?, last: (Long) -> Long?, lead: LeadView?, read: suspend () -> Unit) =
        refresh(id, last, lead, read)

    suspend fun requested(id: Long, lead: LeadView, read: suspend () -> Unit): Boolean {
        val target = members.firstOrNull { it.id == id } ?: return false
        val pull = PairedMailbox.Pull(target.id, target.address)
        return withContext(pull) { refresh(id, null, lead, read) }
    }

    private suspend fun refresh(
        walletId: Long?, last: ((Long) -> Long?)?, lead: LeadView?, read: suspend () -> Unit,
    ): Boolean {
        check(lead == null || lead.walletId == walletId)
        val id = walletId ?: selected ?: members.firstOrNull()?.id
        if (id == null || members.none { it.id == id }) {
            if (id != null) lead?.report(id, null)
            return true
        }
        if (last != null && !due(last(id))) return false
        val before = checks[id]
        var ran = false
        try {
            val round = if (last == null) null else running?.takeIf { it.includesPages }
            val visible = lead?.selected
            val target = members.firstOrNull { it.id == id }
            round?.done?.await()
            if (round == null || (checks[id] === before && due(checkNotNull(last)(id)))) {
                if (visible == null) read()
                else if (target != null && last != null) {
                    val swipe = Swipe.bind(target, lead.afterPull || round != null) {
                        visible() && id == selected && members.any { it.id == id && it.address == target.address } && due(last(id))
                    }
                    if (swipe.eligible()) withContext(swipe) { read() }
                }
            }
            ran = true
        } finally {
            lead?.report(id, checks[id]?.takeIf { ran && it !== before }?.ms)
        }
        return true
    }

    suspend fun <T> round(includesPages: Boolean, afterSuccess: () -> Unit, read: suspend (List<SyncWallet>) -> T): T {
        val swipe = coroutineContext[Swipe]
        if (swipe != null && !swipe.eligible()) throw kotlinx.coroutines.CancellationException("Selection superseded")
        swipe?.subset?.let { return read(it) }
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

    suspend fun background(
        skipRecent: Boolean, last: (Long) -> Long?, cost: () -> Int,
        pages: suspend () -> Unit, read: suspend (Long) -> Unit,
    ) {
        if (members.isEmpty()) return
        val asked = clock.monoMs()
        running?.let { round ->
            round.done.await()
            if (!round.includesPages) pages()
            return
        }
        if (skipRecent) {
            if (clock.monoMs() - lastEnd < JOIN_FINISHED_MS) return
            val now = clock.nowMs()
            if (members.all { w -> last(w.id)?.let { now - it in 0 until PERIODIC_FRESH_MS } == true }) return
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
        val selection = coroutineContext[Swipe]
        if (pull == null) synchronized(claims) {
            if (selection == null) ordinary++ else claims[selection.target.id] = selection
        }
        val key = if (pull == null) JobKey(ROUND_REFRESH) else JobKey(ROUND_REFRESH, requests.incrementAndGet().toString())
        try {
            return queue(JobSpec(key, if (pull == null) Priority.VISIBLE else Priority.USER, cost)) {
                val request = pull ?: synchronized(claims) {
                    if (selection == null || ordinary > 0) null
                    else claims[selected] ?: selection
                }
                val participants = (request as? Swipe)?.subset ?: members
                if (request == null) body(participants) else withContext(request) { body(participants) }
            }
        } finally {
            if (pull == null) synchronized(claims) {
                if (selection == null) ordinary-- else claims.remove(selection.target.id, selection)
            }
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
        const val JOIN_FINISHED_MS = 30_000L
        const val PERIODIC_FRESH_MS = 5 * 60_000L
        const val SKIP_REFRESH_MS = 30_000L
        const val HISTORY_COST = 4
    }
}
