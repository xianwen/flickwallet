package app.flickwallet.model

import app.flickwallet.R
import app.flickwallet.data.sync.PassRegistration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.sync.SyncEngine

import app.flickwallet.core.ChainKind
import app.flickwallet.data.chain.ChainRegistry
import app.flickwallet.data.chain.HistoryFactory
import app.flickwallet.data.history.HistoryClient
import app.flickwallet.data.history.HistoryHosts
import app.flickwallet.data.history.FirstResult
import app.flickwallet.data.history.HistoryBackfill
import app.flickwallet.data.history.HistorySource
import app.flickwallet.data.history.HistorySync
import app.flickwallet.data.history.HostGate
import app.flickwallet.data.history.PagedHistory
import app.flickwallet.data.history.PagedHistoryPass
import app.flickwallet.data.rpc.RpcException
import app.flickwallet.data.store.Store
import app.flickwallet.data.sync.HistoryPass
import app.flickwallet.data.health.HostState
internal class HistoryCoordinator(
    private val scope: CoroutineScope,
    private val net: EthNetwork,
    private val accounts: AccountSession,
    private val syncOf: () -> SyncEngine,
    private val device: DeviceState,
    private val loadWallet: suspend () -> Unit,
    private val clockOf: () -> Clock = { Clock.System },
    private val chainsOf: () -> ChainRegistry,
    private val storeOf: () -> Store,
    private val syncMade: () -> Unit,
) {
    private val sync: SyncEngine get() = syncOf()

    private val clock: Clock = object : Clock {
        override fun nowMs() = clockOf().nowMs()
        override fun monoMs() = clockOf().monoMs()
        override fun elapsedMs() = clockOf().elapsedMs()
    }

    private val pass = HistoryPass(clock)

    internal fun onHistoryHole(@Suppress("UNUSED_PARAMETER") id: Long) {
        historyAllComplete = false
        scope.launch { withContext(Dispatchers.Main) { restartHistory() } }
    }

    private val _history = MutableStateFlow<HistoryBackfill.State?>(null)
    val history: StateFlow<HistoryBackfill.State?> = _history
    private val _historyRunning = MutableStateFlow(false)
    val historyRunning: StateFlow<Boolean> = _historyRunning
    private val _historyNotice = MutableStateFlow<HistoryNotice?>(null)
    val historyNotice: StateFlow<HistoryNotice?> = _historyNotice
    private var historyLoop: Job? = null
    private val historyLock = kotlinx.coroutines.sync.Mutex()
    private val backfills = java.util.concurrent.ConcurrentHashMap<Long, HistoryBackfill>()

    internal val hosts: HistoryHosts by lazy { HistoryHosts.of(DebugEndpoints.historyHosts(net.historyHosts), clock) }

    internal val gate: HostGate get() = hosts.current().gate

    fun hostStates(): List<HostState> = hosts.hostStates()
    @Volatile internal var historyAllComplete = false
        private set

    @Volatile private var stepRan = false

    val historyHost: String get() = hosts.current().host
    private val nextNoticeEpisode = java.util.concurrent.atomic.AtomicLong()
    private val historyRequest = java.util.concurrent.atomic.AtomicReference<Pair<Long, Job>?>(null)
    private val historyWaiters = java.util.concurrent.ConcurrentHashMap<Long, kotlinx.coroutines.CompletableDeferred<Unit>>()

    private val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    private val loopLock = Any()

    private var loopIdle = false

    private fun firstKey(id: Long, stream: String) = "$id/first/$stream"

    private val paged = PagedHistoryPass(clock)

    internal val ethOlder = object : PagedHistory {
        override val pauseMs get() = net.historyHosts.first().caps.pauseMs
        override val gate get() = this@HistoryCoordinator.gate
        override suspend fun account(walletId: Long) = accounts.addressOf(walletId)
        override suspend fun streams(walletId: Long) =
            accounts.addressOf(walletId)?.let { backfillFor(walletId, it) }?.olderStreams().orEmpty()
        override suspend fun next(walletId: Long, stream: String, pace: suspend () -> Unit) =
            accounts.addressOf(walletId)?.let { backfillFor(walletId, it) }?.older(stream)
                ?: FirstResult.Done
    }

    private suspend fun pagedPass(deadline: Long, elapsedDeadline: Long): Boolean {
        val active = accounts._wallet.value?.id
        val chains = chainsOf().pagedStarted()
        if (chains.isEmpty()) return false
        syncMade()
        val ids = historyQueue().map { it.first }.filter { it !in accounts.removedIds }
        val runnable = paged.run(chains, ids, deadline, elapsedDeadline, chainsOf()::order) { pass.priority() != null || accounts._wallet.value?.id != active }
        val now = clock.nowMs()
        for (id in ids) {
            val states = chains.mapNotNull { (kind, _) ->
                paged.status(kind, id)?.let { st -> kind to WalletHistory.firstOf(st.pending, st.failures, false, st.hostWaitUntilMs, st.retrying, now, st.hostWaitWhy) }
            }.toMap()
            if (id in accounts.removedIds) continue
            _historyOf.update { m -> if (m[id]?.paged.orEmpty() == states) m else m + (id to WalletHistory.withPaged(m[id], states)) }
        }
        return runnable
    }

    private fun backfillFor(id: Long, address: String): HistoryBackfill? {
        if (!DebugEndpoints.historyEnabled() || id in accounts.removedIds) return null
        if (accounts.repos[id]?.address?.let { it.isNotEmpty() && it != address } == true) backfills.remove(id)
        return backfills.getOrPut(id) {
            val factory = chainsOf()[ChainKind.ETH].history ?: return null
            factory.backfill(accounts.repoFor(id, address), address)
        }
    }

    internal val ethHistory = HistoryFactory { r, address ->
        HistoryBackfill(
            HistorySync(hosts, r, net, address, clock),
            sync.archive(r, address),
            r,
            clock,
        )
    }

    private fun historyQueue(): List<Pair<Long, String>> {
        val active = accounts._wallet.value
        val rest = accounts._walletList.value.mapNotNull { e -> e.address?.takeIf { e.id !in accounts.removedIds && !e.hidden }?.let { e.id to it } }
        return pass.ordered(PassRegistration.queue(active?.address?.let { active.id to it }, rest))
    }

    private val _historyOf = MutableStateFlow<Map<Long, WalletHistory>>(emptyMap())

    val historyOf: StateFlow<Map<Long, WalletHistory>> = _historyOf

    private val inFlightIds: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private val publishLock = kotlinx.coroutines.sync.Mutex()

    private suspend fun publish(id: Long, address: String? = accounts.addressOf(id)): Unit = publishLock.withLock {
        val hb = address?.let { backfillFor(id, it) } ?: return@withLock
        val now = clock.nowMs()
        val wh = runCatching {
            val streams = hb.catchUpStreams()
            val errors = if (streams.isEmpty()) emptyMap() else hb.catchUpErrors()
            val pending = hb.pendingStreams()
            val failures = pending.mapNotNull { s -> gate.failure(firstKey(id, s))?.let { s to it } }.toMap()
            WalletHistory(
                first = WalletHistory.firstOf(pending, failures, id in inFlightIds, gate.hostWaitUntilMs, gate.retrying, now, gate.hostWaitWhy),
                refresh = WalletHistory.refreshOf(pass.pending(id), streams, errors, gate.hostWaitUntilMs, hb.catchRetryAtMs(), gate.retrying, now, gate.hostWaitWhy),
                caughtAtMs = hb.caughtAtMs(),
            )
        }.getOrNull() ?: return@withLock
        _historyOf.update { it + (id to wh.copy(paged = it[id]?.paged.orEmpty())) }
    }

    private fun markInFlight(id: Long, on: Boolean) {
        if (on) inFlightIds += id else inFlightIds -= id
    }

    suspend fun historyStep(maxMs: Long, fromJob: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        if (accounts._wallet.value == null) loadWallet()
        historyLock.withLock {
            val deadline = clock.nowMs() + maxMs
            val elapsedDeadline = clock.elapsedMs() + maxMs
            gate.retrying = device._foreground.value
            loadHostWait()
            for ((id, a) in historyQueue()) if (id !in _historyOf.value) publish(id, a)
            pass.begin(historyQueue(), ::openCatchUp, { accounts._wallet.value?.id },
                { which -> firstPass(deadline, which) }, { activeCatchUpFirst(deadline, maxMs) })
            if (gate.hostWaitLeftMs() == 0L && pass.revisit()) {
                accounts._wallet.value?.let { requestSwipeCatchUp(it.id) }
            }
            if (pass.priority() != null || historyQueue().any { pass.pending(it.first) }) return@withLock false
            val activeId = accounts._wallet.value?.id
            val found = pass.page(historyQueue(), activeId, ::backfillFor)
            val pagedRunnable = if (found?.recentOnly == true && gate.hostWaitLeftMs() <= 0) false
                else pagedPass(deadline, elapsedDeadline)
            accounts._wallet.value?.let { w -> w.address?.let { a -> backfillFor(w.id, a) }?.let { hb -> runCatching { hb.state() }.getOrNull()?.let { _history.value = it } } }
            finishHistoryWaiters()
            if (gate.hostWaitLeftMs() > 0) return@withLock false
            stepRan = found != null
            val turn = found ?: run {
                settleCatchUp()
                val waiting = historyQueue().any { (id, a) -> runCatching { backfillFor(id, a)?.outstanding() == true }.getOrDefault(false) }
                historyAllComplete = (!waiting || !gate.retrying) && !pagedRunnable && paged.wakeAtMs() == null
                return@withLock historyAllComplete
            }
            if (turn.id == activeId) _historyRunning.value = true
            try {
                val st = turn.run(sync, fromJob, deadline) { pass.priority() != null || (!turn.recentOnly && accounts._wallet.value?.id != activeId) }
                if (turn.id == accounts._wallet.value?.id) _history.value = st
                settleCatchUp(also = turn.id)
                false
            } finally {
                _historyRunning.value = false
            }
        }
    }

    private suspend fun activeCatchUpFirst(deadline: Long, maxMs: Long) {
        val (id, address) = historyQueue().firstOrNull() ?: return
        if (gate.hostWaitLeftMs() > 0) return
        val hb = backfillFor(id, address) ?: return
        if (runCatching { hb.runnableCatchUp().isEmpty() }.getOrDefault(true)) return
        _historyRunning.value = true
        try {
            val until = pass.recentDeadline(deadline, maxMs)
            val st = hb.catchUpStep(until, stop = {
                gate.hostWaitLeftMs() > 0 || historyQueue().firstOrNull() != (id to address)
            }, afterPage = {
                betweenPages(id, until)
                true
            })
            if (id == accounts._wallet.value?.id) _history.value = st
            settleCatchUp(also = id)
        } finally {
            _historyRunning.value = false
        }
    }

    private suspend fun betweenPages(id: Long, deadline: Long) {
        if (clock.nowMs() >= deadline || gate.hostWaitLeftMs() > 0 || !device.online.value) return
        pass.betweenPages(id, deadline, {
            accounts._wallet.value?.takeIf {
                it.address != null && it.id !in accounts.removedIds && accounts.addressOf(it.id) == it.address &&
                    device.online.value && clock.nowMs() < deadline && gate.hostWaitLeftMs() == 0L
            }?.let { w -> w.address?.let { w.id to it } }
        }, ::backfillFor, ::openCatchUp) { settleCatchUp(also = it) }
    }

    @Volatile private var hostRetryLoaded = false

    val historySource: HistorySource = object : HistorySource {
        override suspend fun fetchNewest(walletId: Long, stream: String): FirstResult {
            val address = accounts.addressOf(walletId)
            val hb = address?.let { backfillFor(walletId, it) } ?: return FirstResult.Done
            val job = kotlinx.coroutines.currentCoroutineContext()[Job]
            if (job != null) historyRequest.set(walletId to job)
            markInFlight(walletId, true)
            return try {
                hb.fetchNewest(stream).also { result ->
                    if (result !is FirstResult.Failed) gate.succeeded(firstKey(walletId, stream))
                }
            } finally {
                markInFlight(walletId, false)
                if (job != null) historyRequest.compareAndSet(walletId to job, null)
            }
        }
    }

    private val catchUpWaiters = java.util.concurrent.ConcurrentHashMap<Long, kotlinx.coroutines.CompletableDeferred<Unit>>()

    internal fun capture(id: Long, address: String) {
        pass.capture(id to address, historyQueue())
    }

    internal suspend fun openCaptured(id: Long, address: String) {
        if (id to address in historyQueue()) openCatchUp(id, address)
        wakeLoop()
    }

    internal suspend fun requestCatchUp() {
        val queue = historyQueue()
        pass.request(queue)?.let { (id, a) -> openCatchUp(id, a) }
        wakeLoop()
    }

    internal suspend fun shown(id: Long, address: String) {
        val hb = backfillFor(id, address) ?: return
        if (!pass.show(id, runCatching { hb.caughtAtMs() }.getOrNull()) { id to address in historyQueue() }) return
        openCatchUp(id, address)
        wakeLoop()
    }

    internal suspend fun requestSwipeCatchUp(id: Long) {
        if (!device.online.value) return
        val address = accounts.addressOf(id) ?: return
        val hb = backfillFor(id, address) ?: return
        val at = runCatching { hb.caughtAtMs() }.getOrNull()
        val selected = accounts._wallet.value
        if (selected?.id != id || selected.address != address || id in accounts.removedIds) return
        if (!pass.swipe(id, address, at, gate.hostWaitLeftMs() > 0)) return
        openCatchUp(id, address)
        wakeLoop()
    }

    private suspend fun openCatchUp(id: Long, address: String) {
        if (!pass.pending(id)) return
        storeOf().operation("catch-up") {
            if (pass.claim(id, address)) withContext(kotlinx.coroutines.NonCancellable) { registerCatchUp(id, address) }
        }
    }

    private suspend fun registerCatchUp(id: Long, address: String) {
        val hb = backfillFor(id, address)
        val admitted = hb != null && pass.admit(id, accounts._wallet.value?.id, hb)
        if (admitted) runCatching { hb?.requestCatchUp() }
        if (hb == null) return
        if (!admitted) {
            publish(id, address)
            return
        }
        catchUpWaiters.putIfAbsent(id, kotlinx.coroutines.CompletableDeferred())
        publish(id, address)
    }

    private suspend fun settleCatchUp(also: Long? = null) {
        val active = accounts._wallet.value?.id
        for ((id, a) in historyQueue()) {
            val busy = _historyOf.value[id]?.refresh.let { it is Fetch.Running || it is Fetch.Waiting }
            if (id != active && id != also && !catchUpWaiters.containsKey(id) && !busy) continue
            val hb = backfillFor(id, a) ?: continue
            val streams = runCatching { hb.catchUpStreams() }.getOrDefault(emptyList())
            val failure = if (streams.isEmpty()) null else runCatching { hb.catchUpFailure() }.getOrNull()
            if (streams.isNotEmpty() && failure == null) {
                publish(id, a)
                continue
            }
            catchUpWaiters.remove(id)?.complete(Unit)
            publish(id, a)
        }
    }

    suspend fun awaitNewest(id: Long, address: String): Boolean {
        if (!DebugEndpoints.historyEnabled()) return true
        catchUpWaiters[id]?.await()
        val hb = backfillFor(id, address) ?: return true
        return runCatching { hb.catchUpStreams().isEmpty() && hb.hole() == null }.getOrDefault(false)
    }

    private suspend fun loadHostWait() {
        if (hostRetryLoaded) return
        hostRetryLoaded = true
        historyQueue().forEach { (id, a) -> accounts.repoFor(id, a).meta(HistorySync.META_RETRY_AT)?.toLongOrNull()?.let { gate.holdUntil(minOf(it, clock.nowMs() + HistoryClient.MAX_WAIT_MS)) } }
    }

    private suspend fun firstPass(deadlineMs: Long, which: (Long) -> Boolean) {
        val failedNow = HashSet<Pair<Long, String>>()
        while (clock.nowMs() < deadlineMs && gate.hostWaitLeftMs() == 0L) {
            if (pass.priority()?.let { !which(it.first) } == true) return
            val unit = pass.first(historyQueue(), which, failedNow, ::backfillFor,
                { id, a -> accounts.repoFor(id, a).removed }, { id, stream -> gate.due(firstKey(id, stream)) }) ?: return
            val r = historySource.fetchNewest(unit.first, unit.second)
            if (unit.first == accounts._wallet.value?.id) accounts.addressOf(unit.first)?.let { a -> backfillFor(unit.first, a)?.let { hb -> runCatching { hb.state() }.getOrNull()?.let { _history.value = it } } }
            if (r is FirstResult.Failed) {
                failedNow += unit
                if (r.retryAfterMs == null) gate.failed(firstKey(unit.first, unit.second), r.failure)
            }
            publish(unit.first)
            betweenPages(unit.first, deadlineMs)
        }
    }


    val spinnerMemory = HistorySpinnerMemory()

    internal fun startHistory(): Unit = synchronized(loopLock) {
        val w = accounts._wallet.value ?: return
        if (historyLoop?.isActive == true && !loopIdle) return
        loopIdle = false
        historyLoop = scope.launch(Dispatchers.IO) {
            val me = coroutineContext[Job]
            val first = w.address?.let { backfillFor(w.id, it) }?.state()
            _history.value = first
            if (first == null) return@launch
            while (device._foreground.value) {
                val done = try {
                    historyStep(60_000)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (done) {
                    if (endUnlessWoken(me)) break else continue
                }
                val st = _history.value
                val now = clock.nowMs()
                val pause = if (st?.complete == true) 1_000L else 250L
                val retryAt = if (stepRan && gate.hostWaitLeftMs() == 0L) 0L else
                    listOfNotNull(gate.nextRetryAtMs(), paged.wakeAtMs()).minOrNull() ?: 0L
                val ms = (retryAt - now).coerceIn(pause, 300_000)
                kotlinx.coroutines.withTimeoutOrNull(ms) { wake.receive() }
            }
        }
    }

    private fun endUnlessWoken(me: Job?): Boolean = synchronized(loopLock) {
        if (historyLoop !== me) return true
        if (wake.tryReceive().isSuccess) return false
        loopIdle = true
        true
    }

    internal fun tronKeysAvailable() {
        historyAllComplete = false
        wakeLoop()
    }

    private fun wakeLoop() = synchronized(loopLock) {
        wake.trySend(Unit)
        if (loopIdle) startHistory()
    }

    @androidx.annotation.VisibleForTesting
    internal fun historyLoopRunningForTest(): Boolean = synchronized(loopLock) { historyLoop?.isActive == true && !loopIdle }

    internal fun restartHistory() {
        historyAllComplete = false
        if (pass.priority() != null) {
            wakeLoop()
            startHistory()
            return
        }
        val w = accounts._wallet.value
        historyRequest.get()?.takeIf { it.first != w?.id }?.second?.cancel()
        synchronized(loopLock) {
            historyLoop?.cancel()
            historyLoop = null
            loopIdle = false
        }
        _history.value = null
        startHistory()
    }

    internal fun resetHistoryEpisode(id: Long): kotlinx.coroutines.CompletableDeferred<Unit> {
        gate.forget("$id/")
        if (_historyNotice.value?.walletId == id) _historyNotice.value = null
        return kotlinx.coroutines.CompletableDeferred<Unit>().also { historyWaiters.put(id, it)?.cancel() }
    }

    fun dismissHistoryNotice(episode: Long) {
        if (_historyNotice.value?.episode == episode) _historyNotice.value = null
    }

    internal fun showFinalityFailure(id: Long, failure: RpcException.Finality) {
        if (accounts._wallet.value?.id != id) return
        val notice = HistoryNotice(id, AppText(R.string.finality_notice, "${failure.kind}${failure.safeReason.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""}"), nextNoticeEpisode.incrementAndGet())
        _historyNotice.value = notice
        if (accounts._wallet.value?.id != id) _historyNotice.compareAndSet(notice, null)
    }

    internal fun clearNoticeNotFor(id: Long) {
        _historyNotice.update { n -> n?.takeIf { it.walletId == id } }
    }

    private suspend fun finishHistoryWaiters() {
        for ((id, done) in historyWaiters.entries) {
            if (id in inFlightIds) continue
            val address = accounts.addressOf(id) ?: continue
            val pending = backfillFor(id, address)?.pendingStreams().orEmpty()
            val canStillRun = pending.any { gate.failure(firstKey(id, it)) == null }
            if (!canStillRun && historyWaiters.remove(id, done)) done.complete(Unit)
        }
    }

    internal suspend fun dropBackfill(id: Long) {
        historyLock.withLock {
            backfills.remove(id)
            gate.forget("$id/")
            paged.forget("$id/")
            _historyOf.update { it - id }
        }
    }

    internal suspend fun awaitStep() {
        historyLock.withLock { }
    }

    internal fun stopForWipe() {
        synchronized(loopLock) {
            historyLoop?.cancel()
            loopIdle = false
        }
        backfills.clear()
        gate.forget("")
        paged.forget("")
        _historyOf.value = emptyMap()
        _history.value = null
    }

    internal fun cancelRequestNotFor(id: Long) {
        if (pass.priority() != null) return
        historyRequest.get()?.takeIf { it.first != id }?.second?.cancel()
    }

    internal fun markImported(id: Long) {
        pass.imported(id)
    }

    internal suspend fun markComplete(id: Long, address: String) {
        backfillFor(id, address)?.markComplete()
    }
}
