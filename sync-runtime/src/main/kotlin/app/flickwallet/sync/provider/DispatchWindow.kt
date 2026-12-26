package app.flickwallet.sync.provider

import java.util.ArrayDeque

import app.flickwallet.sync.PairedMailbox
class DispatchWindow(
    private val limits: Limits,
    private val journal: Journal,
    private val elapsed: () -> Long,
) {
    class Limits(val burst: Int, val wire: Int, val reserve: Int, val bytes: Int,
        val perMethod: Map<String, Int>, val slots: Int = 1) {
        init {
            require(burst > 0 && wire > 0 && reserve in 0..burst && bytes > 0 && slots > 0)
            require(perMethod.values.all { it > 0 })
        }
    }

    interface Journal {
        fun prepare(now: Long, units: Int): Long
        fun void(id: Long)
        fun hold(until: Long)
        fun heldUntil(): Long
        fun charged(now: Long): Int
    }

    enum class Lane { PULL, CURRENT, OLDER }
    internal object Archive : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
        object Key : kotlin.coroutines.CoroutineContext.Key<Archive>
    }
    companion object {
        suspend fun lane(): Lane {
            val context = kotlin.coroutines.coroutineContext
            return when {
                context[PairedMailbox.Pull] != null -> Lane.PULL
                context[Archive.Key] != null -> Lane.OLDER
                else -> Lane.CURRENT
            }
        }
    }

    @Synchronized fun waitForHost(): Long {
        check(!dead)
        return (held - elapsed()).coerceAtLeast(0)
    }
    private val pending = ArrayDeque<Claim>()
    private var held = journal.heldUntil()
    private var dead = false
    private var active = 0
    private var writes = 0
    private val debits = ArrayDeque<Pair<Long, Int>>().apply {
        val now = elapsed()
        val retained = journal.charged(now)
        if (retained > 0) add(now to retained)
    }

    class Claim private constructor(
        val lane: Lane, val deadline: Long, val methods: List<String>,
    ) {
        internal companion object {
            fun enqueue(owner: DispatchWindow, lane: Lane, deadline: Long, methods: List<String>): Claim {
                val claim = Claim(lane, deadline, methods.toList())
                owner.pending.add(claim)
                return claim
            }
        }
    }

    fun <Q> split(requests: List<Q>, lane: Lane, method: (Q) -> String, size: (List<Q>) -> Int): List<List<Q>> {
        val cap = minOf(limits.wire, allowance(lane))
        val chunks = mutableListOf<List<Q>>()
        var at = 0
        while (at < requests.size) {
            val counts = HashMap<String, Int>()
            var end = at
            while (end < requests.size && end - at < cap) {
                val key = method(requests[end])
                val count = (counts[key] ?: 0) + 1
                if (count > limits.perMethod.getOrDefault(key, Int.MAX_VALUE) ||
                    size(requests.subList(at, end + 1)) > limits.bytes) break
                counts[key] = count
                end++
            }
            require(end > at) { "Unsupported request at $at" }
            chunks += requests.subList(at, end).toList()
            at = end
        }
        return chunks
    }

    private fun allowance(lane: Lane) = limits.burst - if (lane == Lane.OLDER) limits.reserve else 0

    @Synchronized fun submit(lane: Lane, deadline: Long, methods: List<String>, bytes: Int): Claim {
        require(methods.size in 1..minOf(limits.wire, allowance(lane)) && bytes in 1..limits.bytes)
        require(methods.groupingBy { it }.eachCount().all { (k, n) -> n <= limits.perMethod.getOrDefault(k, Int.MAX_VALUE) })
        return Claim.enqueue(this, lane, deadline, methods)
    }

    @Synchronized fun retire(claim: Claim) { pending.remove(claim) }

    private fun winner(now: Long): Claim? {
        if (dead || writes > 0 || now < held || active >= limits.slots) return null
        while (debits.isNotEmpty() && now - debits.first.first >= 1_000) debits.removeFirst()
        val used = debits.sumOf { it.second }
        return pending.asSequence().filter { now < it.deadline && used + it.methods.size <= allowance(it.lane) }
            .minByOrNull { it.lane }
    }

    private val reserving = mutableSetOf<Claim>()
    fun prepare(claim: Claim): Reservation? {
        val now = synchronized(this) {
            val time = elapsed()
            if (winner(time) !== claim || !reserving.add(claim)) return null
            time
        }
        return try {
            Reservation.prepare(this, claim, now)
        } catch (e: Throwable) {
            synchronized(this) { reserving.remove(claim) }
            throw e
        }
    }

    class Reservation private constructor(
        private val owner: DispatchWindow, private val claim: Claim, val id: Long, private val preparedAt: Long,
    ) {
        private var started = false
        private var done = false
        fun start(): Boolean {
            synchronized(owner) {
                check(!started && !done && owner.reserving.remove(claim))
                if (owner.elapsed() - preparedAt in 0L until 1_000L && owner.winner(owner.elapsed()) === claim) {
                    owner.pending.remove(claim)
                    owner.debits.add(owner.elapsed() to claim.methods.size)
                    owner.active++
                    started = true
                    return true
                }
                done = true
                owner.writes++
            }
            owner.persist { owner.journal.void(id) }
            return false
        }
        fun unsent() {
            synchronized(owner) {
                if (done || started) return
                check(owner.reserving.remove(claim))
                done = true
                owner.writes++
            }
            owner.persist { owner.journal.void(id) }
        }

        fun received(retryAfterMs: Long?) {
            val until = synchronized(owner) {
                check(started && !done)
                done = true
                owner.active--
                if (retryAfterMs == null) return
                owner.held = maxOf(owner.held, owner.elapsed() + retryAfterMs.coerceIn(1, 300_000))
                owner.writes++
                owner.held
            }
            owner.persist { owner.journal.hold(until) }
        }
        internal companion object {
            fun prepare(owner: DispatchWindow, claim: Claim, now: Long): Reservation {
                check(synchronized(owner) { claim in owner.reserving })
                return Reservation(owner, claim, owner.journal.prepare(now, claim.methods.size), now)
            }
        }
    }

    private fun persist(block: () -> Unit) {
        try { block() } catch (e: Throwable) {
            synchronized(this) { dead = true }
            throw e
        } finally {
            synchronized(this) { writes-- }
        }
    }
}
