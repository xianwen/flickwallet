package app.flickwallet.data.sync

import kotlin.random.Random
import app.flickwallet.data.rpc.Backoff
import app.flickwallet.time.Clock

enum class Lane { USER, SHARED }

data class JobKey(val kind: String, val scope: String = "")

class JobSpec(
    val key: JobKey,
    val priority: Priority,
    val cost: Int = 1,
    val dueAtMs: Long? = null,
    val runsWhilePaused: Boolean = false,
    val joinsRunning: Boolean = true,
    val intentId: Long? = null,
)

class Scheduler(private val clock: Clock, private val budget: Budget, private val random: Random = Random.Default) {
    val counters = SyncCounters()

    class Admission private constructor(val id: Long, val kind: Kind) {
        enum class Kind { New, Merged, Joined }

        internal companion object {
            @JvmSynthetic fun submit(owner: Scheduler, spec: JobSpec): Admission {
                val (id, kind) = owner.admit(spec)
                return Admission(id, kind)
            }
        }
    }

    sealed interface Outcome {
        data object Ok : Outcome
        data class RateLimited(val retryAfterMs: Long?, val byServer: Boolean = true) : Outcome
        data object Failed : Outcome
        data object Cancelled : Outcome
    }

    class Started private constructor(val id: Long, val key: JobKey, val priority: Priority, val cost: Int) {
        internal companion object {
            @JvmSynthetic fun select(owner: Scheduler, lane: Lane): Started? {
                val job = owner.select(lane) ?: return null
                return Started(job.id, job.key, job.priority, job.cost)
            }
        }
    }

    private class Queued(val id: Long, val key: JobKey, var priority: Priority, val cost: Int, var dueAtMs: Long, val queuedAtMs: Long, val seq: Long, var whilePaused: Boolean = false, val intentId: Long? = null)

    private class Running(val id: Long, val key: JobKey, val priority: Priority, val lane: Lane, val startedAtMs: Long, val whilePaused: Boolean = false, val intentId: Long? = null)

    private class KeyBackoff(random: Random) {
        val rate = Backoff.rateLimit(random)
        val failure = Backoff.serverError(random)
        var untilMs = 0L
        var rateUntilMs = 0L
    }

    private val queue = ArrayList<Queued>()
    private val running = LinkedHashMap<Long, Running>()
    private val backoffs = HashMap<JobKey, KeyBackoff>()
    private var ids = 1L
    private var seq = 0L
    private var lastBackfillMs = clock.monoMs()

    var paused = false
        private set

    @Volatile private var joinMs: Long = JOIN_MS

    fun submit(spec: JobSpec): Admission = Admission.submit(this, spec)

    private fun admit(spec: JobSpec): Pair<Long, Admission.Kind> {
        val now = clock.monoMs()
        if (spec.intentId == null && spec.priority == Priority.USER && spec.joinsRunning) {
            running.values.filter { it.key == spec.key && it.intentId == null }
                .firstOrNull { r -> r.priority == Priority.USER || now - r.startedAtMs <= joinMs }
                ?.let { return it.id to Admission.Kind.Joined }
        }
        val due = spec.dueAtMs ?: now
        if (spec.intentId == null) queue.firstOrNull { it.key == spec.key && it.intentId == null }?.let { q ->
            if (spec.priority < q.priority) q.priority = spec.priority
            if (due < q.dueAtMs) q.dueAtMs = due
            if (spec.runsWhilePaused) q.whilePaused = true
            return q.id to Admission.Kind.Merged
        }
        val id = ids++
        queue += Queued(id, spec.key, spec.priority, spec.cost, due, now, seq++, spec.runsWhilePaused, spec.intentId)
        return id to Admission.Kind.New
    }

    fun next(lane: Lane): Started? = Started.select(this, lane)

    private fun select(lane: Lane): Queued? {
        if (running.values.any { it.lane == lane }) return null
        val now = clock.monoMs()
        val ready = queue.filter { q ->
            laneOf(q.priority) == lane && q.dueAtMs <= now && (q.priority == Priority.USER || backoffUntil(q.key) <= now) &&
                (lane != Lane.SHARED || !paused || q.whilePaused)
        }
        if (ready.isEmpty()) return null
        val pick = if (lane == Lane.SHARED) pickShared(ready, now) else ready.minWith(compareBy({ it.dueAtMs }, { it.seq })).takeIf { budget.allows(it.cost, Priority.USER) }
        pick ?: return null
        queue.remove(pick)
        running[pick.id] = Running(pick.id, pick.key, pick.priority, lane, now, pick.whilePaused, pick.intentId)
        if (pick.priority == Priority.BACKFILL) lastBackfillMs = now
        counters.attempts.incrementAndGet()
        budget.spent(pick.cost)
        return pick
    }

    private fun pickShared(ready: List<Queued>, now: Long): Queued? {
        if (now - lastBackfillMs >= BACKFILL_EVERY_MS) {
            ready.filter { it.priority == Priority.BACKFILL }.minByOrNull { it.seq }?.let { if (budget.allows(it.cost, Priority.BACKFILL)) return it }
        }
        return ready.sortedWith(compareBy<Queued>({ effective(it, now) }, { it.dueAtMs }, { it.seq }))
            .firstOrNull { budget.allows(it.cost, effective(it, now)) }
    }

    private fun effective(q: Queued, now: Long): Priority {
        if (q.priority <= Priority.VISIBLE) return q.priority
        val steps = ((now - q.queuedAtMs).coerceAtLeast(0) / AGING_MS).toInt()
        return Priority.entries[(q.priority.ordinal - steps).coerceAtLeast(Priority.VISIBLE.ordinal)]
    }

    fun finish(id: Long, outcome: Outcome) {
        val r = running.remove(id) ?: return
        val now = clock.monoMs()
        when (outcome) {
            Outcome.Ok -> backoffs.remove(r.key)
            else -> if (r.priority == Priority.USER) backoffs.remove(r.key) else finishFailed(r, outcome, now)
        }
    }

    private fun finishFailed(r: Running, outcome: Outcome, now: Long) {
        when (outcome) {
            Outcome.Ok -> Unit
            is Outcome.RateLimited -> {
                val b = backoffs.getOrPut(r.key) { KeyBackoff(random) }
                val delay = outcome.retryAfterMs?.coerceIn(RETRY_AFTER_MIN_MS, RETRY_AFTER_MAX_MS) ?: b.rate.next()
                b.untilMs = maxOf(b.untilMs, now + delay)
                if (outcome.byServer) b.rateUntilMs = maxOf(b.rateUntilMs, now + delay)
            }
            Outcome.Failed -> {
                val b = backoffs.getOrPut(r.key) { KeyBackoff(random) }
                b.untilMs = maxOf(b.untilMs, now + b.failure.next())
            }
            Outcome.Cancelled -> Unit
        }
    }

    fun onNetworkBack() {
        val now = clock.monoMs()
        backoffs.values.removeAll { it.rateUntilMs <= now }
        backoffs.values.forEach { it.failure.reset(); it.untilMs = it.rateUntilMs }
    }

    fun onBackground() {
        queue.removeAll { it.priority == Priority.VISIBLE || it.priority == Priority.NEIGHBOUR }
    }

    fun pause(): List<Long> {
        paused = true
        queue.removeAll { it.priority != Priority.USER && !it.whilePaused }
        return running.values.filter { it.priority == Priority.BACKFILL && !it.whilePaused }.map { it.id }
    }

    fun dropQueued(): List<Long> = queue.map { it.id }.also { queue.clear() }

    fun resume() {
        if (!paused) return
        paused = false
        lastBackfillMs = clock.monoMs()
    }

    fun nextWakeMs(): Long? {
        val now = clock.monoMs()
        val busy = running.values.map { it.lane }.toSet()
        return queue.filter { (!paused || it.priority == Priority.USER || it.whilePaused) && laneOf(it.priority) !in busy }.minOfOrNull { q ->
            val p = effective(q, now)
            val backoff = if (q.priority == Priority.USER) 0L else backoffUntil(q.key)
            maxOf(q.dueAtMs, backoff, now + if (budget.allows(q.cost, p)) 0 else budget.waitMs(q.cost, p))
        }
    }

    fun queuedKeys(): List<JobKey> = queue.map { it.key }

    fun runningKeys(): List<JobKey> = running.values.map { it.key }

    fun backoffCount(): Int = backoffs.size

    internal fun withdraw(id: Long) = queue.removeAll { it.id == id }

    fun isQueued(id: Long): Boolean = queue.any { it.id == id }

    private fun backoffUntil(key: JobKey): Long = backoffs[key]?.untilMs ?: 0L

    private fun laneOf(p: Priority) = if (p == Priority.USER) Lane.USER else Lane.SHARED

    companion object {
        const val AGING_MS = 30_000L
        const val BACKFILL_EVERY_MS = 60_000L
        const val JOIN_MS = 2_000L
        const val RETRY_AFTER_MIN_MS = 1_000L
        const val RETRY_AFTER_MAX_MS = 300_000L
    }
}

interface Budget {
    fun allows(cost: Int, p: Priority): Boolean

    fun waitMs(cost: Int, p: Priority): Long

    fun spent(cost: Int) {}

    companion object {
        val UNLIMITED = object : Budget {
            override fun allows(cost: Int, p: Priority) = true
            override fun waitMs(cost: Int, p: Priority) = 0L
        }
    }
}
