package app.flickwallet.data.sync

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import app.flickwallet.observation.RefreshView
import app.flickwallet.observation.view
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import app.flickwallet.data.live.LiveMode
import app.flickwallet.data.live.LiveState
import app.flickwallet.time.Clock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import app.flickwallet.time.Deadline
import app.flickwallet.time.WallInstant

import app.flickwallet.sync.history.HistoryPage
class ReadOrder private constructor(
    private val issuer: ReadMailbox?,
    private val wallet: Long?,
    private val balance: Boolean,
    private val parent: ReadOrder? = null,
    val current: () -> Boolean = { true },
    private val didSave: (Long) -> Unit = {},
    private val keptNewer: () -> Unit = {},
    val publish: (() -> Unit) -> Unit = { it() },
    private val claim: () -> Boolean,
) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<ReadOrder> {
        @JvmSynthetic
        internal fun mailbox(scope: CoroutineScope, clock: Clock, reader: ReadBridge, counters: SyncCounters,
            ticks: AtomicLong) =
            ReadMailbox.create(scope, clock, reader, counters, ticks, ::ReadOrder)
    }

    @Volatile private var receipt: Receipt? = null
    private val command = java.util.concurrent.atomic.AtomicReference<CommitTurn?>()
    val committed get() = receipt?.let { it.disposition != Disposition.RETIRED } == true
    val retired get() = receipt != null && !committed

    private class Receipt private constructor(val disposition: Disposition, val predecessor: Long?, val revision: Long) {
        companion object {
            fun consume(order: ReadOrder, turn: CommitTurn): Receipt {
                val record = turn.consume()
                check(record.nonce === turn && order.command.compareAndSet(turn, null))
                return Receipt(record.disposition, record.predecessor, record.revision)
            }
        }
    }

    suspend fun commit(observation: BalanceObservation): Disposition {
        val owner = checkNotNull(issuer)
        check(balance && observation.order === this && observation.walletId == wallet)
        val turn = CommitTurn.issue(this, observation)
        check(receipt == null && command.compareAndSet(null, turn))
        try {
            owner.persist(turn)
            val saved = Receipt.consume(this, turn)
            receipt = saved
            when (saved.disposition) {
                Disposition.WRITTEN -> {
                    didSave(observation.height)
                    parent?.didSave?.invoke(observation.height)
                }
                Disposition.RETAINED -> {
                    keptNewer()
                    parent?.keptNewer?.invoke()
                }
                Disposition.RETIRED -> Unit
            }
            return saved.disposition
        } finally {
            command.compareAndSet(turn, null)
        }
    }

    fun requireActive() {
        if (!balance && issuer != null && !current()) throw CancellationException("retired wallet")
    }

    fun <T : Any> history(id: Long, target: T, address: String, key: String, cursor: String?, terminal: String) :
        HistoryPage<T>? {
        check(issuer != null && wallet == id && !balance)
        requireActive()
        if (cursor == terminal) return null
        return HistoryPage.open(this, target, address, key, cursor)
    }

    internal val unscoped get() = issuer == null

    fun belongsTo(box: ReadMailbox, id: Long, needsBalance: Boolean) =
        issuer === box && wallet == id && (!needsBalance || balance)

    fun maySave(): Boolean = claim()
}

internal fun interface IssueOrder {
    fun issue(issuer: ReadMailbox, wallet: Long, balance: Boolean, parent: ReadOrder?, current: () -> Boolean, didSave: (Long) -> Unit,
        keptNewer: () -> Unit, publish: (() -> Unit) -> Unit, claim: () -> Boolean): ReadOrder
}

class RefreshIntent private constructor(val id: Long, private val clock: Clock, private val bound: Long) {
    private val began = clock.monoMs()
    internal fun foregroundLeft() = (bound - (clock.monoMs() - began)).coerceAtLeast(0)

    internal fun elapsedNow() = clock.elapsedMs()

    private val deadline = Deadline.start(clock, bound)

    fun remaining() = deadline.remainingMs()

    companion object {
        private val ids = AtomicLong()
        fun accept(clock: Clock, boundMs: Long) = RefreshIntent(ids.incrementAndGet(), clock, boundMs)
    }
}

class TapResult<K : Any> private constructor(
    val walletId: Long,
    val intent: RefreshIntent,
    private val reservations: Map<K, Deferred<ReadResult>>,
) {
    val isCompleted get() = reservations.values.all { it.isCompleted }
    suspend fun await(key: K) = reservations[key]?.await() ?: ReadResult.SKIPPED

    private val settling = java.util.concurrent.atomic.AtomicBoolean()
    private val skipped = java.util.concurrent.atomic.AtomicBoolean()

    suspend fun dispatch(address: String, current: Pair<Long, String>?, read: suspend () -> Unit): Boolean =
        PassOrder.dispatch(walletId, address, current, read).also { if (!it) skipped.set(true) }

    suspend fun <T : RefreshView<T>> settle(
        lock: Any, marks: MutableStateFlow<T>, prices: Job, chains: Job, holdMs: Long, wall: () -> Long,
        shown: StateFlow<Map<Long, Long>>, history: suspend () -> Boolean,
        owns: () -> Boolean, removed: () -> Boolean, retire: () -> Unit,
        join: suspend () -> Pair<LeadView, Boolean>?, joined: (LeadView, Boolean) -> Unit,
        companion: (K, Boolean) -> Unit,
    ) {
        check(!settling.get())
        if (!owns()) return
        check(settling.compareAndSet(false, true))
        var visible = false
        try {
            val work = withTimeoutOrNull(intent.foregroundLeft()) { join() }
            if (work != null) {
                val (flight, started) = work
                check(flight.walletId == walletId)
                joined(flight, started)
                val readMs = withTimeoutOrNull(intent.foregroundLeft()) { flight.lead.await() }
                if (readMs != null) {
                    val wait = minOf((readMs + holdMs - wall()).coerceIn(0L, holdMs), intent.foregroundLeft())
                    visible = withTimeoutOrNull(wait) { history() } == true
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        } finally {
            val skip = skipped.get()
            val mark = when {
                removed() -> RefreshView.Mark.RETIRED
                skip -> RefreshView.Mark.SKIPPED
                visible -> RefreshView.Mark.SHOWN
                else -> RefreshView.Mark.FAILED
            }
            val revision = shown.value
            val now = intent.elapsedNow()
            marks.update { if (owns()) it.settlement(walletId, mark, now, revision) else it }
            if (!skip && !removed() && owns()) awaitCompanions(prices, chains, intent::foregroundLeft)
            val results = reservations.mapValues { (_, read) ->
                if (read.isCompleted) read.await() else if (intent.remaining() == 0L) ReadResult.TIMEOUT else null
            }
            synchronized(lock) {
                if (owns()) {
                    for ((key, result) in results) if (result != null && result != ReadResult.SKIPPED) companion(key, result == ReadResult.SUCCESS)
                    retire()
                    publish(marks, !skip && !removed(), visible)
                }
            }
        }
    }

    private val published = java.util.concurrent.atomic.AtomicBoolean()

    private suspend fun awaitCompanions(prices: Job, chains: Job, remaining: () -> Long) {
        withContext(kotlinx.coroutines.NonCancellable) {
            withTimeoutOrNull(PRICE_WAIT_MS) { prices.join() }
            val left = remaining()
            if (left > 0) withTimeoutOrNull(left) { chains.join() }
        }
    }

    private fun <T : RefreshView<T>> publish(marks: MutableStateFlow<T>, ends: Boolean, ok: Boolean) {
        check(published.compareAndSet(false, true))
        marks.update { if (ends) it.ended(walletId, ok) else it.withoutSpinner(walletId) }
    }

    companion object {
        private const val PRICE_WAIT_MS = 20_000L

        fun start(box: ReadMailbox, id: Long, intent: RefreshIntent) =
            TapResult(id, intent, mapOf(Unit to reserve(box, id, intent)))

        fun <K : Any> register(boxes: Map<K, ReadMailbox>, id: Long, clock: Clock, boundMs: Long): TapResult<K> {
            val intent = RefreshIntent.accept(clock, boundMs)
            return TapResult(id, intent, boxes.mapValues { (_, box) -> reserve(box, id, intent) })
        }

        private fun reserve(box: ReadMailbox, id: Long, intent: RefreshIntent) = box.start(id, Priority.USER, intent)
    }
}

class DispatchWindow private constructor(private val open: () -> Boolean) :
    kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    class End : CancellationException("dispatch window closed")

    companion object Key : kotlin.coroutines.CoroutineContext.Key<DispatchWindow> {
        internal fun read(intent: RefreshIntent?) = DispatchWindow { intent == null || intent.remaining() > 0 }
        fun page(inTime: () -> Boolean) = DispatchWindow(inTime)
        suspend fun check() {
            val context = currentCoroutineContext()
            context.ensureActive()
            context[ReadOrder]?.requireActive()
            if (context[Key]?.open?.invoke() == false) throw End()
        }
    }
}

class ReadMailbox private constructor(
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val reader: ReadBridge,
    private val counters: SyncCounters,
    private val ticks: AtomicLong,
    private val orders: IssueOrder,
) {
    internal companion object {
        @JvmSynthetic
        fun create(scope: CoroutineScope, clock: Clock, reader: ReadBridge, counters: SyncCounters,
            ticks: AtomicLong, orders: IssueOrder) =
            ReadMailbox(scope, clock, reader, counters, ticks, orders)
    }

    internal suspend fun persist(turn: CommitTurn) = reader.persist(turn)

    private val passLock = Mutex()
    @Volatile private var visible: Long? = null
    @Volatile private var members: Set<Long> = emptySet()

    @Volatile private var poll: Job? = null

    fun foreground(periodMs: Long) {
        require(periodMs > 0)
        poll?.cancel()
        poll = scope.launch {
            pollVisible()
            launch { readDue(visibleFirst = false, skipRecent = true) }
            while (true) {
                kotlinx.coroutines.delay(periodMs)
                pollVisible()
            }
        }
    }

    fun background() {
        poll?.cancel()
        poll = null
        cancelVisible()
    }

    suspend fun backgroundPass(skipRecent: Boolean) {
        if (!stopped) readDue(visibleFirst = false, skipRecent = skipRecent)
    }

    fun select(id: Long?, foreground: Boolean = poll != null) {
        val changed = visible != id
        visible = id
        if (changed && foreground) requestVisible(join = true)
    }

    fun refreshDue(id: Long) = due(id, reader.visibleMs)

    private fun requestVisible(join: Boolean): Deferred<ReadResult>? {
        val id = visible ?: return null
        if (stopped || id !in members || !refreshDue(id)) return null
        return start(id, Priority.VISIBLE, join = join, interval = reader.visibleMs)
    }

    suspend fun pollVisible() { requestVisible(join = true)?.await() }

    fun reconnected(foreground: Boolean = poll != null) {
        if (foreground) requestVisible(join = false)
    }

    suspend fun refresh(id: Long?, manual: Boolean, onLeadDone: (Boolean) -> Unit): Boolean {
        val target = id ?: visible ?: return false
        if (stopped || target !in members || !manual && !refreshDue(target)) return false
        val result = start(target, if (manual) Priority.USER else Priority.VISIBLE, interval = reader.visibleMs)
        onLeadDone(result.await() == ReadResult.SUCCESS)
        return true
    }

    suspend fun readDue(visibleFirst: Boolean, skipRecent: Boolean) {
        val askedAt = ticks.incrementAndGet()
        passLock.withLock {
            val v = visible
            val order = if (visibleFirst && v != null) listOf(v) + (members - v) else members.toList()
            for (id in order) {
                if (stopped) return
                val interval = if (!skipRecent) 0L else if (id == v) reader.visibleMs else reader.otherMs
                start(id, if (visibleFirst && id == v) Priority.VISIBLE else Priority.BACKGROUND,
                    interval = interval, cutoff = askedAt).await()
            }
        }
    }

    private class Slot(val address: String?) {
        var generation = 0L
        var pending: Completion? = null
        var saved = 0L
        var automatic: Ticket? = null
        var latest = 0L
        var recovery: Ticket? = null
        var shown = 0L
        var served = 0L
    }

    private class Ticket(val id: Long, val slot: Slot, var generation: Long, val priority: Priority, val intent: RefreshIntent?) {
        val shown = slot.shown
        val answer = CompletableDeferred<ReadResult>()
        lateinit var owner: Job
        @Volatile var started = false
    }

    private data class Snapshot(
        val wallets: Map<Long, ChainReadState> = emptyMap(),
        val live: LiveState = LiveState(mode = LiveMode.CONNECTING),
    )

    private data class Answer(val result: ReadResult, val error: String? = null, val tip: Long? = null, val saved: Boolean = false)

    private data class Completion(val ticket: Ticket, val read: ChainReadState, val tip: Long?)

    private val published = MutableStateFlow(Snapshot())
    val reads = published.view { it.wallets }
    val state = published.view { it.live }
    val head = published.view { it.live.head }
    private val slots = mutableMapOf<Long, Slot>()
    private val active = mutableSetOf<Ticket>()
    private val count = MutableStateFlow(0)
    @Volatile private var stopped = false

    @Synchronized fun wallets(list: List<SyncWallet>) {
        val next = list.associate { it.id to it.address }
        slots.entries.removeAll { (id, slot) ->
            (next[id] != slot.address).also { if (it) reader.retired(id) }
        }
        publishWallets(reads.value.filterKeys { it in slots })
        members = next.keys
        next.forEach { (id, address) -> slots.getOrPut(id) { Slot(address) } }
    }

    @Synchronized internal fun show(target: Target, revision: Long) {
        require(revision > 0)
        val slot = slots[target.id] ?: return
        if (slot.address == target.address && revision > slot.shown) slot.shown = revision
    }

    @Synchronized internal fun residuals(): Map<Long, Long> = slots.entries
        .filter { (_, slot) -> slot.served < slot.shown }
        .associate { (id, slot) -> id to slot.shown }

    internal suspend fun readShown() {
        val targets = synchronized(this) {
            slots.filterValues { it.served < it.shown }.toList().sortedBy { it.first != visible }
        }
        for ((id, slot) in targets) {
            val ticket = synchronized(this) {
                if (stopped || !scope.isActive || slots[id] !== slot || slot.served >= slot.shown ||
                    active.any { it.slot === slot && it.shown == slot.shown } || backingOff(id) || !due(id, reader.visibleMs)) null
                else register(id, slot, if (id == visible) Priority.VISIBLE else Priority.BACKGROUND, null,
                    reads.value[id] ?: ChainReadState())
            } ?: continue
            ticket.owner.start()
            ticket.answer.await()
        }
    }

    @Synchronized private fun served(ticket: Ticket) {
        val slot = ticket.slot
        if (slots[ticket.id] === slot && ticket.shown == slot.shown) slot.served = ticket.shown
    }

    private fun publishWallets(next: Map<Long, ChainReadState>) {
        val previous = reads.value
        published.value = published.value.copy(wallets = next)
        val actual = reads.value
        if (actual.keys != previous.keys.filterTo(mutableSetOf()) { it in slots }) counters.publishSplit.incrementAndGet()
        for ((id, read) in actual) {
            counters.checkPublication(read, previous[id]?.error, active.count { it.id == id && it.slot === slots[id] })
        }
    }

    private fun publish(id: Long, read: ChainReadState, live: LiveState = state.value) {
        val outstanding = active.count { it.id == id && it.slot === slots[id] }
        val next = read.copy(reading = outstanding > 0, outstanding = outstanding)
        published.value = Snapshot(reads.value + (id to next), live)
        counters.checkPublication(published.value.wallets[id], read.error, outstanding)
    }

    @Synchronized fun authority(id: Long): ReadOrder {
        val slot = slots[id]
        val generation = ticks.incrementAndGet()
        fun current() = synchronized(this) { slot != null && slots[id] === slot && !stopped }
        return orders.issue(this, id, false, null, current = ::current, keptNewer = {}, publish = { action -> synchronized(this) { if (current()) action() } },
            didSave = { synchronized(this) { slot?.saved = generation } },
            claim = { synchronized(this) { current() && checkNotNull(slot).saved <= generation } })
    }

    @Synchronized fun fee(id: Long): (String?) -> Unit {
        val slot = slots[id] ?: return {}
        val generation = ticks.incrementAndGet()
        slot.latest = generation
        return { error ->
            synchronized(this) {
                if (slots[id] === slot && slot.latest == generation && !stopped) {
                    slot.latest = ticks.incrementAndGet()
                    if (error == null) recover(id, refresh = true) else noteError(id, error)
                }
            }
        }
    }

    @Synchronized fun noteError(id: Long, message: String) {
        val slot = slots[id] ?: return
        val r = slot.pending?.read ?: reads.value[id] ?: ChainReadState()
        slot.generation = ticks.incrementAndGet()
        slot.latest = slot.generation
        slot.pending = null
        val now = clock.elapsedMs()
        publish(id, r.copy(failingSinceElapsedMs = r.failingSinceElapsedMs ?: now, endedElapsedMs = now, error = message, historyOnly = false, result = ReadResult.FAILED))
    }

    fun recover(id: Long, refresh: Boolean) {
        val ticket = synchronized(this) {
            val slot = slots[id] ?: return
            val r = reads.value[id] ?: return
            fun failed(read: ChainReadState?) = read?.failingSinceElapsedMs != null && !read.historyOnly
            if (!failed(r) && !failed(slot.pending?.read)) return
            val prior = slot.pending?.read ?: r
            val clean = if (prior.historyOnly) prior else prior.copy(
                failingSinceElapsedMs = null, error = null, failures = 0, retryAtMs = null, result = null,
            )
            slot.generation = ticks.incrementAndGet()
            slot.pending = null
            slot.latest = slot.generation
            if (!refresh || stopped || !scope.isActive) {
                publish(id, clean)
                return
            }
            val waiting = slot.recovery
            if (waiting != null && !waiting.started && waiting.owner.isActive) {
                waiting.generation = ticks.incrementAndGet()
                slot.latest = waiting.generation
                publish(id, clean)
                return
            }
            register(id, slot, Priority.USER, null, clean).also { slot.recovery = it }
        }
        ticket.owner.start()
    }

    @JvmSynthetic
    internal fun start(id: Long, priority: Priority, intent: RefreshIntent? = null, join: Boolean = true, interval: Long = 0, cutoff: Long = Long.MAX_VALUE): Deferred<ReadResult> =
        if (intent != null) enqueue(id, Priority.USER, intent, false, 0, Long.MAX_VALUE)
        else enqueue(id, priority, null, join, interval, cutoff)

    @JvmSynthetic
    internal fun enqueue(id: Long, priority: Priority, intent: RefreshIntent?, join: Boolean, interval: Long, cutoff: Long): Deferred<ReadResult> {
        val ticket = synchronized(this) {
            val slot = slots[id]
            if (stopped || !scope.isActive || slot == null) return CompletableDeferred(ReadResult.SKIPPED)
            if (priority != Priority.USER) {
                val read = slot.pending?.read ?: reads.value[id]
                if ((read?.retryAtMs ?: Long.MIN_VALUE) > clock.elapsedMs() ||
                    (read?.goodEndTick ?: Long.MIN_VALUE) > cutoff ||
                    read?.goodElapsedMs?.let { clock.elapsedMs() - it in 0 until interval } == true) {
                    return CompletableDeferred(ReadResult.SKIPPED)
                }
                if (join) (slot.automatic?.takeIf { it.owner.isActive } ?: active.lastOrNull { it.slot === slot && it.owner.isActive })?.let {
                    if (intent != null) counters.joinedUserIntent.incrementAndGet()
                    return it.answer
                }
            }
            register(id, slot, priority, intent, reads.value[id] ?: ChainReadState())
        }
        ticket.owner.start()
        return ticket.answer
    }

    private fun register(id: Long, slot: Slot, priority: Priority, intent: RefreshIntent?, read: ChainReadState): Ticket {
        val t = Ticket(id, slot, ticks.incrementAndGet(), priority, intent)
        active += t
        count.value = active.size
        slot.latest = t.generation
        if (priority != Priority.USER) slot.automatic = t
        publish(id, read)
        var answer = Answer(ReadResult.CANCELLED)
        t.owner = scope.launch(CoroutineName("chain-read"), start = CoroutineStart.LAZY) {
            answer = execute(t)
        }
        t.owner.invokeOnCompletion { cause ->
            val result = if (cause == null) answer else Answer(ReadResult.CANCELLED)
            finish(t, result)
            t.answer.complete(result.result)
        }
        return t
    }

    private suspend fun execute(t: Ticket): Answer {
        return try {
            val order = orderFor(t)
            if (t.priority == Priority.VISIBLE) {
                counters.attempts.incrementAndGet()
                return body(t, order)
            }
            val intent = t.intent
            if (intent?.remaining() == 0L) return Answer(ReadResult.TIMEOUT, "timeout")
            val job = reader.schedule(t.id, t.priority, intent?.id ?: t.generation) { body(t, order) }
            try {
                if (intent == null) return job.await() as Answer
                withTimeoutOrNull(intent.remaining()) { job.await() as Answer }
                    ?: Answer(ReadResult.TIMEOUT, "timeout", saved = order.committed)
            } finally {
                job.cancel()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Answer(ReadResult.FAILED, e.message ?: "error")
        }
    }

    suspend fun direct(entry: Target, read: suspend (ReadOrder) -> Long?): Long? {
        val caller = currentCoroutineContext()[Job]!!
        val session = scope.coroutineContext[Job]
        val ticket = synchronized(this) {
            check(!stopped && scope.isActive)
            val slot = slots[entry.id]?.takeIf { it.address == entry.address } ?: Slot(entry.address)
            Ticket(entry.id, slot, ticks.incrementAndGet(), Priority.USER, null).also {
                it.owner = caller
                it.started = true
                slot.latest = it.generation
                active += it
                count.value = active.size
                if (slots[entry.id] === slot) publish(entry.id, reads.value[entry.id] ?: ChainReadState())
            }
        }
        val shutdown = session?.invokeOnCompletion { caller.cancel() }
        val parent = currentCoroutineContext()[ReadOrder]?.takeIf { it.unscoped }
        val order = orderFor(ticket, parent)
        var answer = Answer(ReadResult.CANCELLED)
        try {
            return withContext(order) { read(order) }.also { answer = completed(order, it) }
        } catch (failure: Exception) {
            if (failure !is CancellationException) answer = Answer(ReadResult.FAILED, failure.message, saved = order.committed)
            throw failure
        } finally {
            shutdown?.dispose()
            finish(ticket, answer)
            ticket.answer.complete(answer.result)
        }
    }

    private fun orderFor(t: Ticket, parent: ReadOrder? = null) = orders.issue(this, t.id, true, parent,
            current = { synchronized(this) { t in active && slots[t.id] === t.slot } && parent?.current() != false },
            claim = { synchronized(this) { t in active && slots[t.id] === t.slot && t.slot.saved <= t.generation } },
            publish = { action -> synchronized(this) { if (slots[t.id] === t.slot) action() } },
            keptNewer = { served(t) },
            didSave = {
                synchronized(this) {
                    t.slot.saved = t.generation
                    served(t)
                }
            },
        )

    private fun completed(order: ReadOrder, tip: Long?): Answer = when {
        order.committed ->
            Answer(ReadResult.SUCCESS, tip = tip)
        order.retired || !order.maySave() -> Answer(ReadResult.SKIPPED)
        else -> Answer(ReadResult.FAILED, reader.noKeyError)
    }

    private suspend fun body(t: Ticket, order: ReadOrder): Answer {
        return try {
            currentCoroutineContext().ensureActive()
            if (!order.current()) return Answer(ReadResult.SKIPPED)
            if (t.intent?.remaining() == 0L) return Answer(ReadResult.TIMEOUT, "timeout")
            synchronized(this) { t.started = true }
            val wallet = reader.resolve(t.id) ?: return Answer(ReadResult.SKIPPED)
            if (!wallet.available()) return Answer(ReadResult.FAILED, reader.noKeyError)
            if (t.intent?.remaining() == 0L) return Answer(ReadResult.TIMEOUT, "timeout")
            val tip = withContext(order + DispatchWindow.read(t.intent)) { wallet.read() }
            completed(order, tip)
        } catch (_: DispatchWindow.End) {
            Answer(ReadResult.TIMEOUT, "timeout", saved = order.committed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            when (reader.failure(e)) {
                ReadFailure.RATE_LIMITED -> Answer(ReadResult.RATE_LIMITED, e.message)
                ReadFailure.TIMEOUT -> Answer(ReadResult.TIMEOUT, e.message)
                ReadFailure.OTHER -> Answer(ReadResult.FAILED, e.message ?: "error")
            }.copy(saved = order.committed)
        }
    }

    @Synchronized private fun finish(t: Ticket, answer: Answer) {
        active.remove(t)
        val slot = t.slot
        if (slot.automatic === t) slot.automatic = null
        if (slot.recovery === t) slot.recovery = null
        val id = t.id
        if (answer.result == ReadResult.TIMEOUT) counters.timedOut.incrementAndGet()
        if (answer.result == ReadResult.RATE_LIMITED) counters.rateLimited.incrementAndGet()
        if (slots[id] !== slot) {
            counters.staleCommitRejected.incrementAndGet()
        } else {
            val eligible = answer.result != ReadResult.CANCELLED && answer.result != ReadResult.SKIPPED &&
                (answer.result != ReadResult.TIMEOUT || t.started)
            val r = reads.value[id] ?: ChainReadState()
            if (eligible) {
                val pending = slot.pending
                if (t.generation <= slot.generation || (pending != null && pending.ticket.generation > t.generation)) {
                    counters.staleCommitRejected.incrementAndGet()
                } else {
                    if (pending != null) counters.staleCommitRejected.incrementAndGet()
                    val prior = pending?.read ?: r
                    slot.pending = Completion(t, completedRead(t, answer, prior), answer.tip)
                }
            }
            val best = slot.pending
            if (best == null || active.any { it.slot === slot && it.generation > best.ticket.generation }) {
                publish(id, r)
            } else {
                slot.pending = null
                slot.generation = best.ticket.generation
                val live = if (best.read.result == ReadResult.SUCCESS) {
                    LiveState(mode = LiveMode.LIVE, head = best.tip ?: head.value, lastHeadAtMs = best.read.goodAtMs)
                } else state.value
                publish(id, best.read, live)
            }
        }
        count.value = active.size
    }

    private fun completedRead(t: Ticket, answer: Answer, prior: ChainReadState): ChainReadState {
        val now = WallInstant(clock.nowMs()).millis
        val elapsed = clock.elapsedMs()
        val good = ChainReadState(goodAtMs = now, goodEndTick = ticks.incrementAndGet(), endedElapsedMs = elapsed)
        if (answer.result == ReadResult.SUCCESS) return good.copy(goodElapsedMs = elapsed, result = answer.result)
        val base = if (answer.saved) good.copy(goodElapsedMs = elapsed) else prior
        val n = base.failures + 1
        val wait = minOf(reader.backoffMaxMs, reader.backoffFirstMs shl (n - 1).coerceAtMost(4))
        return base.copy(failingSinceElapsedMs = base.failingSinceElapsedMs?.takeUnless { base.historyOnly } ?: elapsed, endedElapsedMs = elapsed, error = answer.error, historyOnly = answer.saved,
            failures = n, retryAtMs = (elapsed + wait).takeUnless { answer.saved }, result = answer.result)
    }

    fun due(id: Long, interval: Long): Boolean {
        val last = reads.value[id]?.goodElapsedMs ?: return true
        return clock.elapsedMs() - last !in 0 until interval
    }

    fun backingOff(id: Long) = (reads.value[id]?.retryAtMs ?: Long.MIN_VALUE) > clock.elapsedMs()
    fun quiet() = count.value == 0
    suspend fun awaitIdle() {
        count.first { it == 0 }
        reader.awaitIdle()
    }

    fun cancelVisible() {
        val direct = synchronized(this) {
            active.filter { it.priority == Priority.VISIBLE }.onEach {
                if (it.slot.automatic === it) it.slot.automatic = null
            }
        }
        direct.forEach { it.owner.cancel() }
    }

    fun networkBack() {
        synchronized(this) {
            for (slot in slots.values) {
                val held = slot.pending ?: continue
                if (held.read.failures > 0) {
                    slot.generation = held.ticket.generation
                    slot.pending = null
                }
            }
            publishWallets(reads.value.mapValues { it.value.copy(failures = 0, retryAtMs = null) })
        }
        cancelVisible()
    }

    @Synchronized fun resume() { stopped = false }

    fun stop() {
        val jobs = synchronized(this) { stopped = true; active.map { it.owner } }
        jobs.forEach { it.cancel() }
        poll?.cancel()
        poll = null
    }
}
