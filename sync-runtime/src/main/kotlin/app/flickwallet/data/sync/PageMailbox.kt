package app.flickwallet.data.sync

import java.util.concurrent.ConcurrentHashMap
import app.flickwallet.time.Clock

import app.flickwallet.sync.PairedMailbox
class PageMailbox(private val clock: Clock) {
    private class Pull private constructor(val target: Pair<Long, String>) {
        companion object {
            fun capture(target: Pair<Long, String>) = Pull(target)
        }
        val opened = mutableSetOf<Long>()
        var promoted = false
    }

    private var running: Pull? = null
    private val pulls = linkedMapOf<Pair<Long, String>, Pull>()

    @Synchronized fun capture(target: Pair<Long, String>, queue: List<Pair<Long, String>>) {
        if (target !in queue) return
        pulls[target] = Pull.capture(target)
        request(queue)
    }

    @Synchronized fun order(queue: List<Pair<Long, String>>): List<Pair<Long, String>> {
        pulls.keys.retainAll(queue.toSet())
        val first = priority() ?: return queue
        return PairedMailbox.Order.current(queue, queue.firstOrNull()?.first,
            first.first, PairedMailbox.Kind.RECENT) { it.first }
    }
    @Synchronized fun priority() = pulls.keys.firstOrNull()
    @Synchronized private fun served(pull: Pull) {
        if (pulls[pull.target] === pull) pulls.remove(pull.target)
    }
    private val imported = ConcurrentHashMap.newKeySet<Long>()
    private val owed = ConcurrentHashMap.newKeySet<Long>()
    private val attempted = ConcurrentHashMap<Long, Long>()

    fun imported(id: Long) { imported += id }
    fun pending(id: Long) = id in owed
    @Synchronized fun claim(id: Long, @Suppress("UNUSED_PARAMETER") address: String): Boolean = owed.remove(id)

    fun request(queue: List<Pair<Long, String>>): Pair<Long, String>? {
        owed += queue.map { it.first }
        return queue.firstOrNull()
    }

    private val shown = ConcurrentHashMap.newKeySet<Long>()
    suspend fun show(id: Long, caughtAt: Long?, member: () -> Boolean): Boolean {
        val last = maxOf(attempted[id] ?: 0L, caughtAt ?: 0L)
        val age = clock.nowMs() - last
        if (age in 0 until 30_000L) kotlinx.coroutines.delay(30_000L - age)
        if (!member()) return false
        shown += id
        owed += id
        return true
    }

    private fun due(id: Long, caughtAt: Long?): Boolean {
        val last = listOfNotNull(attempted[id], caughtAt).maxOrNull() ?: return true
        return clock.nowMs() - last !in 0 until BatchMailbox.SKIP_REFRESH_MS
    }

    private var deferred = false

    @Synchronized fun revisit(): Boolean {
        if (!deferred || pulls.isNotEmpty()) return false
        deferred = false
        return true
    }

    @Synchronized fun swipe(target: Pair<Long, String>, caughtAt: Long?, held: Boolean = false): Boolean {
        deferred = held || pulls.isNotEmpty()
        val open = !deferred && due(target.first, caughtAt)
        if (open) owed += target.first
        return open
    }

    suspend fun admit(id: Long, selected: Long?, caughtAt: suspend () -> Long?): Boolean {
        val pull = synchronized(this) { pulls.values.firstOrNull() }
        if (!shown.remove(id) && id != pull?.target?.first && (id != selected || pull != null)) {
            val at = caughtAt()
            if (id == selected && !due(id, at)) return false
            if (id != selected && at != null && clock.nowMs() - at in 0 until 10 * 60_000L) return false
            if (pull != null && due(id, at)) synchronized(this) { pull.opened += id }
        }
        attempted[id] = clock.nowMs()
        return true
    }

    suspend fun begin(
        queue: List<Pair<Long, String>>, open: suspend (Long, String) -> Unit, selected: () -> Long?,
        sweep: suspend ((Long) -> Boolean) -> Unit, recent: suspend () -> Unit,
    ): Long? {
        val pull = synchronized(this) { pulls.values.firstOrNull() }
        val targets = order(queue)
        targets.filter { it.first in owed }.take(4).forEach { (id, a) -> open(id, a) }
        val active = pull?.target?.first ?: selected()
        running = pull
        try {
            sweep { it == active }
            recent()
        } finally {
            running = null
        }
        if (pull != null) served(pull)
        if (priority() == null) sweep { it != active }
        return active
    }

    private class Superseded : kotlinx.coroutines.CancellationException()
    private class Promotion(val admit: () -> Unit) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
        companion object Key : kotlin.coroutines.CoroutineContext.Key<Promotion>
    }

    internal companion object {
        fun admitPromotion(context: kotlin.coroutines.CoroutineContext) {
            context[Promotion]?.admit?.invoke()
        }
    }

    suspend fun betweenPages(
        id: Long, visible: () -> Pair<Long, String>?, caught: suspend (Long, String) -> Long?,
        open: suspend (Long, String) -> Unit, page: suspend (Long, String, () -> Boolean) -> Unit,
    ) {
        val pull = running ?: return
        if (pull.target.first != id || pull.promoted) return
        fun owns() = synchronized(this) { pulls.values.singleOrNull() === pull }
        while (owns()) {
            val target = visible() ?: return
            val (next, address) = target
            if (next == id) return
            val at = caught(next, address)
            if (visible() != target) continue
            val registered = synchronized(this) { next in pull.opened }
            if (!registered) {
                if (!due(next, at) || !owns()) return
                owed += next
                open(next, address)
            } else if (at != null && clock.nowMs() - at in 0 until BatchMailbox.SKIP_REFRESH_MS) return
            if (visible() != target) continue
            if (!owns()) return
            val turn = Promotion {
                synchronized(this) {
                    if (!owns() || visible() != target) throw Superseded()
                    check(!pull.promoted)
                    pull.promoted = true
                }
            }
            try {
                kotlinx.coroutines.withContext(turn) {
                    page(next, address) { !owns() || visible() != target }
                }
            } catch (_: Superseded) {
                continue
            }
            if (pull.promoted || visible() == target) return
        }
    }

    fun recentDeadline(deadline: Long, allowance: Long) = minOf(deadline, clock.nowMs() + allowance / 2)

    suspend fun first(
        queue: List<Pair<Long, String>>, which: (Long) -> Boolean, skip: Set<Pair<Long, String>>,
        streams: suspend (Long, String, Boolean) -> List<String>, due: (Long, String) -> Boolean,
    ): Pair<Long, String>? {
        val eligible = queue.filter { which(it.first) }
        for (extra in listOf(false, true)) {
            for ((id, a) in eligible) {
                for (stream in streams(id, a, extra)) {
                    val unit = id to stream
                    if (unit !in skip && due(id, stream)) return unit
                }
            }
        }
        return null
    }

    suspend fun <R> execute(mailbox: BatchMailbox, id: Long, fromJob: Boolean, body: suspend () -> R): R =
        mailbox.page(id, imported.remove(id), fromJob, body)
}
