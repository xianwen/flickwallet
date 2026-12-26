package app.flickwallet.data.sync

import java.util.concurrent.atomic.AtomicBoolean
import app.flickwallet.data.history.HistoryBackfill
import app.flickwallet.data.rpc.Clock

class HistoryPass(clock: Clock) {
    private val order = PageMailbox(clock)
    fun capture(target: Pair<Long, String>, queue: List<Pair<Long, String>>) = order.capture(target, queue)
    fun ordered(queue: List<Pair<Long, String>>) = order.order(queue)
    fun priority() = order.priority()
    fun imported(id: Long) = order.imported(id)
    fun pending(id: Long) = order.pending(id)
    fun claim(id: Long, address: String) = order.claim(id, address)
    fun request(queue: List<Pair<Long, String>>) = order.request(queue)
    suspend fun show(id: Long, caughtAt: Long?, member: () -> Boolean) = order.show(id, caughtAt, member)
    fun swipe(id: Long, address: String, caughtAt: Long?, held: Boolean) = order.swipe(id to address, caughtAt, held)
    fun revisit() = order.revisit()
    suspend fun admit(id: Long, selected: Long?, source: HistoryBackfill) =
        order.admit(id, selected) { runCatching { source.caughtAtMs() }.getOrNull() }
    fun recentDeadline(deadline: Long, allowance: Long) = order.recentDeadline(deadline, allowance)
    suspend fun begin(
        queue: List<Pair<Long, String>>, open: suspend (Long, String) -> Unit, selected: () -> Long?,
        sweep: suspend ((Long) -> Boolean) -> Unit, recent: suspend () -> Unit,
    ) = order.begin(queue, open, selected, sweep, recent)

    suspend fun betweenPages(
        id: Long, deadline: Long, visible: () -> Pair<Long, String>?,
        source: (Long, String) -> HistoryBackfill?, open: suspend (Long, String) -> Unit,
        settle: suspend (Long) -> Unit,
    ) = order.betweenPages(id, visible, { next, address -> source(next, address)?.caughtAtMs() }, open) { next, address, stop ->
        val history = source(next, address) ?: return@betweenPages
        history.catchUpStep(deadline, stop, afterPage = { false })
        settle(next)
    }

    suspend fun first(
        queue: List<Pair<Long, String>>, which: (Long) -> Boolean, skip: Set<Pair<Long, String>>,
        source: (Long, String) -> HistoryBackfill?, removed: (Long, String) -> Boolean,
        due: (Long, String) -> Boolean,
    ) = order.first(queue, which, skip, { id, address, extra ->
        val hb = source(id, address)
        if (hb == null || removed(id, address) || hb.isComplete()) emptyList() else hb.pendingStreams(extra)
    }, due)

    class Turn private constructor(
        private val pass: HistoryPass, val id: Long, private val history: HistoryBackfill,
        val recentOnly: Boolean,
    ) {
        private val used = AtomicBoolean()
        suspend fun run(engine: SyncEngine, fromJob: Boolean, deadline: Long, stop: () -> Boolean): HistoryBackfill.State {
            check(used.compareAndSet(false, true))
            return pass.order.execute(engine.batches, id, fromJob) {
                if (recentOnly) history.catchUpStep(deadline, stop)
                else history.step(deadline, stop)
            }
        }

        internal companion object {
            suspend fun select(pass: HistoryPass, queue: List<Pair<Long, String>>, active: Long?,
                source: (Long, String) -> HistoryBackfill?): Turn? {
                val (target, recent) = PassOrder.next(queue, active, source, { it.runnable() },
                    { it.runnableCatchUp().isNotEmpty() }, { true }) ?: return null
                val (id, address) = target
                return Turn(pass, id, checkNotNull(source(id, address)), recent)
            }
        }
    }

    suspend fun page(queue: List<Pair<Long, String>>, active: Long?, source: (Long, String) -> HistoryBackfill?) =
        Turn.select(this, queue, active, source)
}
