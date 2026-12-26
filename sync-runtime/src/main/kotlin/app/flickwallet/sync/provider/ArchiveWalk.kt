package app.flickwallet.sync.provider

import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import app.flickwallet.time.Clock

import app.flickwallet.sync.history.Descent
class ArchiveWalk<P : Any> internal constructor(
    private val ranked: () -> List<P>, private val node: (P) -> BatchPeer,
) {
    private class Chunk(val from: Long, val to: Long)
    private val waiting = Chunk(-1, -1)
    enum class Outcome { OK, RANGE_TOO_BIG, ARCHIVE_REFUSED, FAILED }

    suspend fun fillGap(
        from: Long, to: Long, clock: Clock, deadlineMs: Long, stop: () -> Boolean,
        onCovered: suspend (Long) -> Unit, scanRange: suspend (P, Long, Long) -> Outcome,
    ): Boolean {
        val ranges = HashMap<String, Long>()
        val noArchive = HashSet<String>()
        var end = to
        while (end >= from) {
            if (stop() || clock.nowMs() >= deadlineMs) return false
            val state = ranked().firstOrNull { !node(it).held && node(it).id !in noArchive } ?: return false
            val size = ranges.getOrPut(node(state).id) { node(state).range.coerceAtLeast(1) }
            val start = Descent.next(from - 1, end, size, from)?.first ?: return true
            when (scanRange(state, start, end)) {
                Outcome.OK -> {
                    onCovered(start)
                    end = start - 1
                }
                Outcome.RANGE_TOO_BIG -> if (size == 1L) return false else ranges[node(state).id] = size / 2
                Outcome.ARCHIVE_REFUSED -> noArchive += node(state).id
                Outcome.FAILED -> return false
            }
        }
        return true
    }

    suspend fun descend(
        lowStart: Long, floorBlock: Long, clock: Clock, deadlineMs: Long, stop: () -> Boolean,
        onLow: suspend (Long) -> Unit, scan: suspend (P, Long, Long) -> Outcome,
    ): Long {
        var low = lowStart
        if (low <= floorBlock) return low

        val lock = Mutex()
        var nextTo = low - 1
        val retry = ArrayDeque<Chunk>()
        val finished = TreeMap<Long, Long>()
        val ranges = ConcurrentHashMap<String, Long>()

        var inFlight = 0

        suspend fun take(size: Long): Chunk? = lock.withLock {
            retry.removeFirstOrNull()?.let { r ->
                val c = if (r.to - r.from + 1 > size) Chunk(r.to - size + 1, r.to).also { retry.addFirst(Chunk(r.from, r.to - size)) } else r
                inFlight++
                return@withLock c
            }
            if (nextTo < floorBlock) return@withLock if (inFlight > 0) waiting else null
            val c = Chunk(maxOf(floorBlock, nextTo - size + 1), nextTo)
            nextTo = c.from - 1
            inFlight++
            c
        }

        suspend fun finish(c: Chunk) = lock.withLock {
            inFlight--
            finished[c.to] = c.from
            while (true) {
                val from = finished.remove(low - 1) ?: break
                low = from
            }
            onLow(low)
        }

        suspend fun giveBack(vararg cs: Chunk) = lock.withLock {
            inFlight--
            cs.forEach { retry.addLast(it) }
        }

        suspend fun allDone() = lock.withLock { retry.isEmpty() && nextTo < floorBlock && inFlight == 0 }

        coroutineScope {
            for (state in ranked()) {
                launch {
                    var pause = 500L
                    while (clock.nowMs() < deadlineMs && !stop()) {
                        if (node(state).held) {
                            if (allDone()) break
                            delay(500)
                            continue
                        }
                        val size = ranges.getOrPut(node(state).id) { node(state).range.coerceAtLeast(1) }
                        val c = take(size) ?: break
                        if (c === waiting) {
                            delay(200)
                            continue
                        }
                        val outcome = try {
                            scan(state, c.from, c.to)
                        } catch (e: CancellationException) {
                            giveBack(c)
                            throw e
                        } catch (_: Exception) {
                            Outcome.FAILED
                        }
                        when (outcome) {
                            Outcome.ARCHIVE_REFUSED -> {
                                giveBack(c)
                                break
                            }
                            Outcome.OK -> {
                                finish(c)
                                pause = 500L
                            }
                            Outcome.RANGE_TOO_BIG -> {
                                ranges[node(state).id] = (size / 2).coerceAtLeast(1)
                                val mid = c.from + (c.to - c.from) / 2
                                if (c.to > c.from) giveBack(Chunk(mid + 1, c.to), Chunk(c.from, mid)) else giveBack(c)
                            }
                            Outcome.FAILED -> {
                                giveBack(c)
                                delay(pause)
                                pause = (pause * 2).coerceAtMost(30_000)
                            }
                        }
                    }
                }
            }
        }
        return low
    }
}
