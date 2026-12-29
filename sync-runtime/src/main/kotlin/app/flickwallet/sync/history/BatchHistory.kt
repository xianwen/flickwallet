package app.flickwallet.sync.history

import java.util.Collections
import app.flickwallet.data.sync.Disposition
import app.flickwallet.data.sync.SyncWallet
import app.flickwallet.proof.NativeCommit

object BatchHistory {
    fun current(local: Long?, @Suppress("UNUSED_PARAMETER") tip: Long?) = local

    class Window private constructor(
        val from: Long, val to: Long, wallets: List<SyncWallet>, expected: Map<Long, Long>,
        private val recorded: MutableMap<Long, Long> = HashMap(),
        private var roof: Long = to,
    ) {
        val wallets: List<SyncWallet> = Collections.unmodifiableList(ArrayList(wallets))
        val expected: Map<Long, Long> = Collections.unmodifiableMap(LinkedHashMap(expected))
        fun only(wallet: SyncWallet): Window {
            check(wallet in wallets)
            return Window(from, to, listOf(wallet), mapOf(wallet.id to expected.getValue(wallet.id)), recorded, roof).also { it.defer = defer }
        }

        @JvmSynthetic internal fun acknowledge(move: Move) {
            check(move.id in expected)
            recorded[move.id] = to
        }

        @JvmSynthetic internal fun covers(id: Long) = (recorded[id] ?: Long.MIN_VALUE) >= to

        private val unread = HashMap<Long, LongRange>()

        @Synchronized fun unread(id: Long, blocks: LongRange) {
            check(id in expected && !blocks.isEmpty())
            val old = unread[id]
            unread[id] = if (old == null) blocks else minOf(old.first, blocks.first)..maxOf(old.last, blocks.last)
        }

        @JvmSynthetic @Synchronized internal fun unreadOf(id: Long): LongRange? = unread[id]

        internal var defer = false
            private set
        internal fun resume(head: Long, last: Boolean) {
            require(head >= to)
            roof = head
            defer = last
        }
        fun finishPoll() = resume(to, true)
        internal fun top() = roof

        fun end(cap: Long) = minOf(to, cap)

        fun advance(id: Long, current: Long?, cap: Long): Move? {
            val position = current ?: Long.MIN_VALUE
            if (position < expected.getValue(id)) return null
            val last = end(cap)
            return Move.window(this, id, current, if (last == to) roof else last)
        }

        companion object {
            @JvmSynthetic fun plan(wallets: List<SyncWallet>, cursors: Map<Long, Long>, end: Long, range: Long): Window? {
                val behind = wallets.filter { (cursors[it.id] ?: end) < end }
                if (behind.isEmpty()) return null
                val from = Descent.next(behind.minOf { cursors.getValue(it.id) }, end, range.coerceAtLeast(1), 0)?.first ?: return null
                val to = end
                val included = behind.filter { cursors.getValue(it.id) < to }
                return Window(from, to, included, included.associate { it.id to cursors.getValue(it.id) })
            }
        }
    }

    class Scan(wallets: List<SyncWallet>, starts: Map<Long, Long>, private val head: Long,
        private val limit: Int, private val byteLimit: Long,
    ) {
        private val members = wallets.toList()
        private val active = wallets.toMutableList()
        private val cursors = HashMap(starts)
        private var ceiling = head
        private var remaining = limit
        private var range = Long.MAX_VALUE
        private var error: Throwable? = null
        private var progressed = false
        private var pending: Window? = null
        private var finished = false

        fun next(available: Long): Window? {
            check(!finished && pending == null)
            if (remaining <= 0) return null
            val window = Window.plan(active, cursors, ceiling, minOf(range, available)) ?: return null
            window.resume(head, remaining == 1)
            remaining--
            pending = window
            return window
        }

        fun moved(window: Window, ids: Set<Long>, failed: Set<Long>, bytes: Long) {
            check(window === pending && !finished)
            check(ids.all(window::covers))
            pending = null
            ids.filter { window.defer || cursors.getValue(it) >= window.from - 1 }.forEach { cursors[it] = head }
            ceiling = window.from - 1
            active.removeAll { it.id in failed }
            if (ids.isNotEmpty()) progressed = true
            if (bytes > byteLimit) range = ((window.to - window.from + 1) / 2).coerceAtLeast(1)
        }

        fun failed(window: Window, failure: Throwable, tooBig: Boolean) {
            check(window === pending && !finished)
            pending = null
            val size = window.to - window.from + 1
            if (tooBig && size > 1) {
                range = size / 2
                return
            }
            error = failure
            active.removeAll { it.id in window.expected }
        }

        fun finish(touched: Set<Long>): Completion = Completion.close(this, touched)

        class Completion private constructor(val complete: Set<Long>, val newLogs: Set<Long>) {
            internal companion object {
                @JvmSynthetic internal fun close(scan: Scan, touched: Set<Long>): Completion {
                    check(!scan.finished && scan.pending == null)
                    scan.finished = true
                    val complete = scan.members.filter { (scan.cursors[it.id] ?: Long.MIN_VALUE) >= scan.head }
                        .mapTo(LinkedHashSet()) { it.id }
                    if (!scan.progressed && complete.size < scan.members.size) scan.error?.let { throw it }
                    return Completion(Collections.unmodifiableSet(complete), Collections.unmodifiableSet(HashSet(touched)))
                }
            }
        }
    }

    class Move private constructor(
        val id: Long, val position: Long, val skipped: LongRange?, val write: Boolean, private val window: Window? = null,
    ) {
        private var reserved = false
        private var revision: Long? = null
        private var retired = false
        private var consumed = false

        @Synchronized fun reserve(wallet: Long) {
            check(id == wallet && !reserved && write)
            reserved = true
        }

        @Synchronized @JvmSynthetic fun committed(record: NativeCommit) {
            check(reserved && revision == null && record.nonce === this)
            retired = record.disposition == Disposition.RETIRED
            check(retired || record.disposition == Disposition.WRITTEN)
            revision = record.revision
        }

        @Synchronized fun consume(wallet: Long): Long? {
            check(id == wallet && !consumed && (!write || revision != null))
            consumed = true
            if (retired) return null
            window?.acknowledge(this)
            return position
        }

        companion object {
            @JvmSynthetic internal fun window(window: Window, id: Long, current: Long?, end: Long): Move {
                val previous = current ?: Long.MIN_VALUE
                check(previous >= window.expected.getValue(id) && end <= window.top())
                val unread = window.unreadOf(id)
                if (previous < window.from - 1) {
                    if (window.defer && end == window.top()) {
                        val gap = previous + 1 until window.from
                        val skipped = if (unread == null) gap else minOf(gap.first, unread.first)..maxOf(gap.last, unread.last)
                        return Move(id, end, skipped, true, window)
                    }
                    return Move(id, previous, unread, false, window)
                }
                return Move(id, maxOf(previous, end), unread, previous < end, window)
            }
            @JvmSynthetic fun start(id: Long, current: Long?, head: Long, depth: Long): Move = when {
                current == null -> {
                    val floor = (head - depth).coerceAtLeast(0)
                    Move(id, floor, if (floor > 0) 1L..floor else null, true)
                }
                current < head - depth -> Move(id, head - depth, current + 1..head - depth, true)
                else -> Move(id, current, null, false)
            }
            @JvmSynthetic fun subscribed(id: Long, current: Long?, head: Long): Move? {
                if (current != null && current < head - 2) return null
                val next = maxOf(current ?: 0, head - 1)
                return if (current == next) null else Move(id, next, null, true)
            }
            @JvmSynthetic fun baseline(id: Long, requested: Long, observed: Long) = Move(id, minOf(requested, observed), null, true)
            @JvmSynthetic fun opened(id: Long, head: Long, lookback: Long) = Move(id, (head - lookback).coerceAtLeast(0), null, true)
        }
    }

    fun closed(logs: Boolean, indexed: Boolean) = logs && indexed
    fun indexed(done: Boolean, capped: Boolean, original: LongRange?, current: LongRange?, armed: Boolean) =
        done && !capped && original != null && original == current && armed

    enum class Stop { END, CAP, CONTINUE }

    fun page(target: Long?, lowest: Long?, valid: Int, added: Int, terminal: Boolean, page: Int, limit: Int, floor: Long?): Stop {
        val reached = when {
            target != null -> (lowest ?: Long.MAX_VALUE) <= target
            floor != null -> lowest != null && lowest <= floor
            else -> valid > 0 && added == 0
        }
        return when {
            terminal || reached -> Stop.END
            page + 1 >= limit -> Stop.CAP
            else -> Stop.CONTINUE
        }
    }

    fun first(valid: Int, ended: Boolean, pages: Int, extra: Int) = valid > 0 || ended || pages > extra
    fun depth(gap: LongRange?, original: Long?, recheck: Boolean, oldest: Long?) = when {
        gap != null -> original ?: gap.first
        recheck -> oldest ?: 0L
        else -> null
    }
    fun archiveTop(head: Long, margin: Long) = head - margin
    fun archiveEnded(mark: Long, floor: Long) = mark <= floor
}
