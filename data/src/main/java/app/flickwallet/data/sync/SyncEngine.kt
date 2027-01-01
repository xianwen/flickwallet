package app.flickwallet.data.sync

import app.flickwallet.sync.history.BatchHistory
import app.flickwallet.data.live.CheckedStore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import app.flickwallet.data.eth.EthReads
import app.flickwallet.data.eth.Head
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.live.LiveMode
import app.flickwallet.data.live.LiveState
import app.flickwallet.data.live.WsEvent
import app.flickwallet.data.live.WsSession
import app.flickwallet.data.model.EndpointConfig
import app.flickwallet.data.model.Hex
import app.flickwallet.data.rpc.BroadcastResult
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.rpc.EndpointPool
import app.flickwallet.data.rpc.EndpointState
import app.flickwallet.data.rpc.RpcCall
import app.flickwallet.data.rpc.RpcException
import app.flickwallet.data.rpc.RpcResult
import app.flickwallet.data.send.CheckedTx
import app.flickwallet.data.store.WalletRepository

import app.flickwallet.data.eth.AccountScanner
import app.flickwallet.data.history.LogBackfill
import app.flickwallet.data.live.DropPolicy
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.rpc.HostDispatch
import app.flickwallet.data.rpc.OkHttpTransport
import app.flickwallet.data.send.SendService
class SyncEngine(
    val reads: EthReads,
    pool: EndpointPool,
    internal val repoFor: (Long) -> WalletRepository,
    internal val scope: CoroutineScope,
    internal val clock: Clock = Clock.System,
    internal val checked: CheckedStore = CheckedStore(),
    private val wsFactory: ((List<JsonValue>) -> WsSession)? = null,
    random: Random = Random.Default,
    reserve: Double = P0_RESERVE,
    private val onHole: suspend (Long) -> Unit = {},
    internal val onFinality: (Long, RpcException.Finality) -> Unit = { _, _ -> },
    private val closeDelayMs: Long = 5_000,
    private val bgEveryMs: Long = BG_EVERY_MS,
    private val bgWindowMs: Long = BG_WINDOW_MS,
    dropPolicy: DropPolicy = DropPolicy(),
    private val busyWallets: (suspend () -> Set<Long>)? = null,
    private val refreshTimeoutMs: Long = REFRESH_TIMEOUT_MS,
) : ChainLifecycle {
    @Volatile internal var chain: EthChainSync? = null
        private set

    internal fun bind(owner: EthChainSync) {
        check(chain == null)
        chain = owner
    }

    internal val asked = java.util.concurrent.ConcurrentHashMap<ReadOrder, Long>()

    private val pendingSink = PendingApplier(reads, repoFor, clock, dropPolicy, onUntimed = ::requestBlockTimes)
    private val provider = RegisteredRpc(pool)
    private val scheduler = Scheduler(clock, BucketBudget({ provider.budget }, reserve), random)
    private val driver = SyncDriver(scope, clock, scheduler)

    private val blockTimesWanted = AtomicBoolean(false)

    private val blockTimesRunning = AtomicBoolean(false)

    @Volatile private var blockTimesRetries = 0

    private val blockTimesHealed = AtomicBoolean(false)

    private val blockTimesOwed = AtomicLong(0)

    private val balances = BalanceProjection(clock, onUntimed = ::requestBlockTimes)

    val scanner = LogScanner(reads, repoFor, clock, onHole, onUntimed = ::requestBlockTimes)
    private val direct = provider.direct

    private val backfills = java.util.concurrent.ConcurrentHashMap<Pair<Long, String>, TxBackfill>()

    private fun backfillOf(w: SyncWallet) = backfills.getOrPut(w.id to w.address.lowercase()) { TxBackfill(reads, repoFor(w.id), w.address, direct) }

    private val finality = FinalityPass(
        reads, repoFor, clock, provider,
        onReorg = { id -> backfills.filterKeys { it.first == id }.values.forEach { it.forgetSenders() } },
    )

    @Volatile private var lastFinalityHead: Long? = null

    internal val batches = driver.batches
    private val wallets get() = batches.members

    private val _state = MutableStateFlow(LiveState())

    override val state: StateFlow<LiveState> = _state

    private val _wsEndpoint = MutableStateFlow<String?>(null)
    val wsEndpoint: StateFlow<String?> = _wsEndpoint

    private val writeLock = Mutex()
    private val logBlocks = HashSet<Long>()
    @Volatile private var logsLive = false
    private var headsSeen = 0L
    @Volatile private var lastPolledBlock: Long? = null
    @Volatile private var lastHead: Pair<Long, Long>? = null
    private var ws: WsSession? = null
    private val lifetime = batches.lifetime
    val foreground get() = lifetime.foreground

    override fun setWallets(list: List<SyncWallet>) {
        val changed = batches.reconcile(list, ::forget, scanner::keepBaselineChecked)
        if (changed) ws?.setFilters(logFilters())
    }

    @Synchronized override fun setVisible(walletId: Long?) {
        batches.select(walletId)
    }

    private fun participant(group: List<SyncWallet>): SyncWallet? {
        val current = visible() ?: return null
        return group.firstOrNull { it.id == current.id && it.address == current.address }
    }

    private fun forget(ids: Set<Long>) {
        ids.forEach(pendingSink::forget)
        ids.forEach(checked::forget)
        backfills.keys.removeAll { it.first in ids }
    }

    fun walletAddress(walletId: Long): String? = wallets.firstOrNull { it.id == walletId }?.address

    private fun visible(): SyncWallet? = batches.first()

    fun logFilters(): List<JsonValue> = if (wallets.isEmpty()) emptyList() else scanner.filters(wallets)

    val endpointStates: List<EndpointState> get() = provider.endpoints

    fun rankedEndpoints(): List<EndpointState> = provider.ranked

    fun allDown(): Boolean = provider.allDown()

    fun nextTryAtMs(): Long = provider.nextTryAtMs()

    fun replaceEndpoints(list: List<EndpointConfig>) = provider.replaceEndpoints(list)

    suspend fun probeEndpoints() = provider.probe()

    private val scheduled = provider.scheduled(batches)

    fun sendService(repo: WalletRepository, address: String) =
        SendService(reads, scheduled, repo, address)

    suspend fun scanAccounts(addresses: List<String>) =
        AccountScanner(reads, scheduled).scan(addresses)

    suspend fun priceFeed(feed: String) = reads.parseFeed(direct.call(reads.feedCall(feed)))

    fun archive(repo: WalletRepository, address: String) =
        LogBackfill(provider.history, reads, repo, address)

    suspend fun feeHistory(): JsonValue = batches.fees { direct.call(reads.feeHistoryCall()) }

    suspend fun openHistory(repo: WalletRepository, imported: Boolean) {
        val head = batches.immediate(1) { Hex.quantityLong(direct.call(reads.blockNumberCall()).string) }
        repo.advanceHistory(BatchHistory.Move.opened(repo.walletId, head, if (imported) IMPORT_LOGS_BACK else 0L))
        repo.noteBaselineHead(head)
    }

    fun activeJobKinds(): Set<String> = driver.activeKinds()

    suspend fun checkChains() = provider.checkChains(reads.net.chainId)

    suspend fun backfillFees(walletId: Long, hashes: Set<String>? = null) {
        val w = wallets.firstOrNull { it.id == walletId } ?: return
        batches.immediate(10) { backfillOf(w).backfillFees(hashes) }
    }

    suspend fun backfillSenders(walletId: Long) {
        val w = wallets.firstOrNull { it.id == walletId } ?: return
        batches.senders(walletId, TxBackfill.SENDER_ROWS * 2) { backfillOf(w).backfillSenders() }
    }

    override suspend fun awaitIdle() = writeLock.withLock { }

    override fun refreshDue(walletId: Long) = chain?.refreshDue(walletId) ?: true

    @Volatile internal var beforeManualReadForTest: suspend () -> Unit = {}

    internal suspend fun read(id: Long) = when {
        DispatchWindow.manual() -> { beforeManualReadForTest(); batches.pulled(id) { runRefresh() } }
        !foreground -> backgroundRound()
        else -> runRefresh()
    }

    private suspend fun backgroundRound() =
        batches.background({ roundCost() + 2 }, ::scanLogsAfterJoinedRound) { backgroundRoundBody(it) }

    private suspend fun runRefresh() {
        batches.pull(roundCost()) {
            try {
                withTimeout(refreshTimeoutMs) {
                    provider.checkChains(reads.net.chainId)
                    writeLock.withLock {
                        runCatching { fillBlockTimes() }
                        val plans = plans()
                        fullRound(
                            "latest", withBlockNumber = true, plans, withFinalized = plans.any { it.awaitsFinal },
                            logsTo = lastHead?.first, followLogs = true, mode = "refresh", recordIdleFinality = true,
                        )
                    }
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                throw RpcException.Timeout()
            }
        }
        visible()?.let { v ->
            scope.launch {
                runCatching {
                    batches.repair(v.id, 10 + TxBackfill.SENDER_ROWS * 2) {
                        runCatching { backfillOf(v).backfillFees() }
                        runCatching { backfillOf(v).backfillSenders() }
                    }
                }
            }
        }
    }

    private class BlockFill(val asked: Int, val saved: Int, val failed: Boolean)

    private suspend fun blocksMissingTime(): List<Long> {
        val w = visible() ?: return emptyList()
        return repoFor(w.id).blocksMissingTime(BLOCK_TIMES_MAX)
    }

    private suspend fun fillBlockTimes(): BlockFill {
        val w = visible() ?: return BlockFill(0, 0, false)
        val repo = repoFor(w.id)
        val blocks = repo.blocksMissingTime(BLOCK_TIMES_MAX)
        if (blocks.isEmpty()) return BlockFill(0, 0, false)
        val r = try {
            direct.batch(blocks.map { reads.blockCall(it) })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return BlockFill(blocks.size, 0, true)
        }
        val times = blocks.indices.mapNotNull { i ->
            val header = (r.getOrNull(i) as? RpcResult.Ok)?.value
            runCatching { header?.get("timestamp")?.stringOrNull?.let { blocks[i] to Hex.quantityLong(it) * 1000 } }.getOrNull()
        }.toMap()
        repo.saveBlockTimes(reads.net.chainId, times)
        return BlockFill(blocks.size, times.size, r.size != blocks.size || r.any { it is RpcResult.Err } || times.size < blocks.size)
    }

    fun requestBlockTimes() {
        blockTimesOwed.incrementAndGet()
        blockTimesWanted.set(true)
        if (!blockTimesRunning.compareAndSet(false, true)) return
        scope.launch { runBlockTimes() }
    }

    private suspend fun runBlockTimes() {
        var dropped = false
        try {
            var due: Long? = null
            while (true) {
                if (due == null && !blockTimesWanted.getAndSet(false)) break
                val seen = blockTimesOwed.get()
                val count = blocksMissingTime().size
                if (count == 0) {
                    blockTimesOwed.compareAndSet(seen, 0)
                    due = null
                    continue
                }
                val fill = try {
                    batches.times(count, due) { fillBlockTimes() }
                } catch (e: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e
                    blockTimesWanted.set(true)
                    dropped = true
                    return
                } catch (_: Exception) {
                    BlockFill(count, 0, true)
                }
                if (fill.failed) {
                    if (blockTimesRetries >= BLOCK_TIMES_RETRY_MS.size) {
                        due = null
                        continue
                    }
                    due = clock.monoMs() + BLOCK_TIMES_RETRY_MS[blockTimesRetries++]
                    continue
                }
                blockTimesRetries = 0
                due = null
                if (fill.asked >= BLOCK_TIMES_MAX && fill.saved > 0) blockTimesWanted.set(true) else blockTimesOwed.compareAndSet(seen, 0)
            }
        } finally {
            blockTimesRunning.set(false)
            if (!dropped && blockTimesWanted.get()) requestBlockTimes()
        }
    }

    private suspend fun fillOwedBlockTimes() {
        val seen = blockTimesOwed.get()
        if (seen == 0L) return
        val fill = try {
            fillBlockTimes()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        if (fill.failed) return
        if (fill.asked >= BLOCK_TIMES_MAX && fill.saved > 0) requestBlockTimes() else blockTimesOwed.compareAndSet(seen, 0)
    }

    enum class HeadWork { BATCH, ETH_ONLY, FAILED }

    @Volatile private var headWork = HeadWork.FAILED

    @Volatile private var riseHeld = false

    suspend fun onHead(head: Head): HeadWork = try {
        batches.head(head.number) { writeLock.withLock { headWork = headBody(head) } }
        headWork
    } catch (e: RpcException) {
        HeadWork.FAILED
    }

    private suspend fun headBody(head: Head): HeadWork {
        val v = visible() ?: return HeadWork.FAILED
        headsSeen++
        val suppressRise = checkReorg(head) || riseHeld
        if (_state.value.mode == LiveMode.LIVE && logsLive && !gapFilled) scope.launch { runCatching { gapFill() } }
        if (_state.value.mode == LiveMode.LIVE && logsLive && gapFilled) {
            scanner.noteBaselineHeads(wallets, head.number)
            for (w in wallets) scanner.subscribed(w.id, head.number)
        }
        repoFor(v.id).recordHead(head.number, head.hash, chainId = reads.net.chainId, timeMs = head.timestamp * 1000)
        lastHead = head.number to clock.nowMs()
        _state.value = _state.value.copy(head = head.number, lastHeadAtMs = clock.nowMs())
        val plans = plans()
        val due = headsSeen == 1L || plans.any { it.hasCalls } || logBlocks.any { it <= head.number } ||
            head.number % FULL_EVERY == 0L || stale()
        logBlocks.removeAll { it <= head.number }
        val withFinalized = head.number % 32 == 0L && plans.any { it.awaitsFinal }
        if (due) {
            val d = fullRound(
                Hex.quantity(head.number), withBlockNumber = false, plans, withFinalized,
                knownBlock = head.number, suppressRise = suppressRise, mode = "websocket",
            )
            if (wallets.all { d.decoded(it.id) }) riseHeld = false
            return HeadWork.BATCH
        }
        val repo = repoFor(v.id)
        val call = reads.ethBalanceCall(v.address, Hex.quantity(head.number))
        val result = ws?.request(call) ?: direct.call(call)
        val accepted = balances.push(repo, result, head.number, suppressRise) ?: return HeadWork.ETH_ONLY
        markChecked(accepted, head.number)
        if (v.id in accepted.ids && wallets.size == 1) riseHeld = false
        return HeadWork.ETH_ONLY
    }

    private fun stale(): Boolean {
        val box = chain?.mailbox ?: return true
        return wallets.any { box.due(it.id, STALE_MS) }
    }

    private suspend fun checkReorg(head: Head): Boolean {
        val repo = repoFor(visible()?.id ?: return false)
        val sameHeight = repo.blockHash(head.number)
        val parent = repo.blockHash(head.number - 1)
        val parentMismatch = parent != null && !parent.equals(head.parentHash, ignoreCase = true)
        val heightMismatch = sameHeight != null && !sameHeight.equals(head.hash, ignoreCase = true)
        if (!parentMismatch && !heightMismatch) return false
        var n = head.number - 1
        while (n > head.number - 64) {
            val ours = repo.blockHash(n) ?: break
            val theirs = direct.call(reads.blockCall(n))["hash"].stringOrNull
            if (ours.equals(theirs, ignoreCase = true)) break
            n--
        }
        val fork = n + 1
        repo.dropHeadsAfter(n)
        repo.revertFrom(app.flickwallet.core.ChainKind.ETH, fork, clock.nowMs())
        riseHeld = true
        logBlocks += scanner.scan(wallets, head.number, logLane()).newLogs.map { b -> b + 1 }
        return true
    }

    private suspend fun plans(): List<PendingPlan> {
        val busy = busyWallets?.let { q -> runCatching { q() }.getOrNull() }
        val v = visible()?.id
        return wallets.filter { busy == null || it.id in busy || it.id == v }.map { w -> pendingSink.plan(w) }
    }

    private fun roundCost(): Int = (wallets.size + RoundBuilder.BALANCE_GROUP - 1) / RoundBuilder.BALANCE_GROUP + 3

    private suspend fun fullRound(
        blockTag: String,
        withBlockNumber: Boolean,
        plans: List<PendingPlan>,
        withFinalized: Boolean,
        logsTo: Long? = null,
        knownBlock: Long? = null,
        suppressRise: Boolean = false,
        hedge: Boolean = true,
        followLogs: Boolean = false,
        mode: String = "websocket",
        recordIdleFinality: Boolean = false,
        throttleFinality: Boolean = false,
        logsLag: Long = 0,
    ): BatchVerification<AssetId> {
        return batches.round(logsTo != null || followLogs, afterSuccess = {
            if (blockTimesHealed.compareAndSet(false, true)) requestBlockTimes()
        }) { ws ->
            var cursors: Map<Long, Long> = emptyMap()
            var owedBaselines: Set<Long> = emptySet()
            if (logsTo != null) {
                owedBaselines = scanner.owedBaselines(ws)
                cursors = scanner.starts(ws, logsTo)
            }
            val response = provider.round(logsTo != null, !hedge) { range ->
                val b = RoundBuilder()
                b.balances(reads, ws, withBlockNumber, blockTag)
                val included = ws.mapTo(hashSetOf()) { it.id }
                val parts = plans.filter { it.walletId in included }.map { p -> p to b.part(Part.Kind.PENDING, setOf(p.walletId), p.calls) }
                val window = if (logsTo != null && range != null) scanner.plan(ws, cursors, logsTo, range) else null
                window?.let { w -> b.part(Part.Kind.LOGS, w.wallets.map { it.id }.toSet(), scanner.calls(w)) }
                RegisteredRpc.Plan(b.build(), parts, window, ws, withBlockNumber, knownBlock)
            }
            val plan = response.plan
            val results = response.results
            val target = response.target
            val round = plan.round
            val window = plan.window
            val pendingParts = plan.pending
            val d = response.balances(reads) ?: throw RpcException.AllFailed(null)
            val by = response.source
            val head = d.block
            if (withBlockNumber && head != null && !provider.noteHead(by, head)) {
                throw RpcException.AllFailed(RpcException.Malformed(IllegalStateException("$HEAD_AHEAD: $head")))
            }
            if (head != null && owedBaselines.isNotEmpty()) scanner.fillBaselines(owedBaselines, head)
            if (withBlockNumber && d.block != null) _state.value = _state.value.copy(head = d.block)
            for (w in ws) runCatching { balances.project(d, repoFor(w.id), suppressRise) }
            val followUp = provider.followUp(hedge)
            pendingParts.forEach { (p, part) ->
                if (part != null) runCatching { pendingSink.apply(p, part.of(results), followUp) }.onFailure { d.pendingFailed(p.walletId) }
            }
            val touched = HashSet<Long>()
            if (window != null) {
                val cap = (head ?: window.to) - logsLag
                if (mode == "polling") window.finishPoll()
                val applied = scanner.apply(window, round.part(Part.Kind.LOGS)!!.of(results), touched, capTo = cap)
                if (applied == null) {
                    val fixedTarget = target!!
                    val recovered = runCatching { scanner.scan(ws, cap, LogLane { fixedTarget }) }.getOrNull()
                    d.recovered(window.wallets.map { it.id }, recovered?.complete.orEmpty())
                    recovered?.newLogs?.let { touched += it }
                }
                if (!followLogs) {
                    val end = logsTo!!
                    val reach = minOf(end, (head ?: end) - logsLag)
                    val range = target!!.range
                    for (w in ws) {
                        val before = cursors[w.id] ?: continue
                        if (applied != null && before < window.from - 1) d.restrict(listOf(w.id), emptySet())
                        else d.progress(w.id, before, scanner.cursor(w.id), reach, range)
                    }
                }
            }
            if (followLogs && head != null) {
                val behind = ws.filter { (scanner.cursor(it.id) ?: -1L) < head }
                if (behind.isNotEmpty()) {
                    val lane = target?.let { t -> LogLane { t } } ?: logLane()
                    val r = runCatching { scanner.scan(ws, head, lane, maxWindows = FOLLOW_WINDOWS) }.getOrNull()
                    r?.newLogs?.let { touched += it }
                    d.restrict(behind.map { it.id }, r?.complete.orEmpty())
                }
            }
            logBlocks += touched.map { it + 1 }
            var finalityError: RpcException? = null
            if (withFinalized || recordIdleFinality) {
                val v = participant(ws)
                val awaiting = ws.filter { w -> plans.any { it.walletId == w.id && it.awaitsFinal } }
                val last = lastFinalityHead
                val due = !throttleFinality || last == null || head == null || head - last >= FinalityPass.FINALITY_EVERY
                if (withFinalized && awaiting.isNotEmpty() && due) {
                    val targets = (listOfNotNull(v?.takeIf { recordIdleFinality && it !in awaiting }) + awaiting)
                    try {
                        finality.run(targets, mode, head)
                        lastFinalityHead = head
                    } catch (e: RpcException.Finality) {
                        finalityError = e
                        d.restrict(awaiting.map { it.id }, emptySet())
                    }
                } else if (recordIdleFinality && v != null && awaiting.isEmpty()) {
                    finality.recordIdle(v, mode, head)
                }
            }
            val credit = d.finish()
            markChecked(credit, d.block ?: 0)
            fillOwedBlockTimes()
            d.block?.let { lastHead = it to clock.nowMs() }
            finalityError?.let { throw it }
            d
        }
    }

    private suspend fun markChecked(credit: BatchVerification.Credit, block: Long) {
        val now = clock.nowMs()
        val box = chain?.mailbox
        for ((id, target) in credit.take()) {
            val repo = target as WalletRepository
            check(id == repo.walletId)
            val waiting = if (box == null) emptyList() else asked.keys.filter { it.belongsTo(box, id, needsBalance = true) }
            if (waiting.count { asked.computeIfPresent(it) { _, _ -> block } != null } > 0) continue
            try {
                box?.direct(Target(id, repo.address)) { order -> block.also { checked.commit(order, repo, block, now) } }
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
            } catch (_: Exception) {
            }
        }
    }

    private fun logLane() = provider.logs

    suspend fun gapFill() {
        batches.gap {
            writeLock.withLock {
                if (wallets.isEmpty()) return@withLock
                val target = logLane().target()
                val headResult = target.send(listOf(reads.blockNumberCall())).single() as? RpcResult.Ok
                    ?: throw RpcException.AllFailed(null)
                val head = Hex.quantityLong(headResult.value.string)
                val r = scanner.scan(wallets, head, LogLane { target })
                logBlocks += r.newLogs.map { it + 1 }
                if (r.complete.size == wallets.size) gapFilled = true
            }
        }
    }

    @Volatile private var gapFilled = false

    suspend fun onEvent(e: WsEvent) {
        when (e) {
            is WsEvent.Subscribed -> {
                gapFilled = false
                logsLive = true
                stopPolling()
                _state.value = _state.value.copy(mode = LiveMode.LIVE)
                scope.launch { runCatching { gapFill() } }
            }
            is WsEvent.NewHead -> {
                val from = ws?.connectedTo?.value ?: WS_SOURCE
                if (provider.noteHead(from, e.head.number)) onHead(e.head)
            }
            is WsEvent.Transfer -> writeLock.withLock {
                scanner.onTransfer(wallets, e.event)?.let { logBlocks += it + 1 }
            }
            is WsEvent.Closed -> {
                logsLive = false
                if (_state.value.mode == LiveMode.LIVE) _state.value = _state.value.copy(mode = LiveMode.CONNECTING)
            }
            WsEvent.Unavailable -> startPolling()
        }
    }

    fun startPolling() = lifetime.startPolling(
        started = { _state.value = _state.value.copy(mode = LiveMode.POLLING) },
        read = ::pollOnce,
        failure = {},
        outstanding = ::anyInFlight,
    )

    fun stopPolling() = lifetime.stopPolling()

    private suspend fun anyInFlight(): Boolean = wallets.any { w -> repoFor(w.id).watched(app.flickwallet.core.ChainKind.ETH).any { it.status.inFlight } }

    suspend fun pollOnce() {
        if (wallets.isEmpty()) return
        batches.poll(roundCost() + 2) {
            provider.checkChains(reads.net.chainId)
            writeLock.withLock {
                val plans = plans()
                val d = fullRound(
                    "latest", withBlockNumber = true, plans, withFinalized = plans.any { it.awaitsFinal },
                    logsTo = lastPolledBlock, mode = "polling", throttleFinality = true,
                )
                d.block?.let { b ->
                    lastPolledBlock = b
                    lastHead = b to clock.nowMs()
                    scanner.noteBaselineHeads(wallets, b)
                }
            }
        }
    }

    private suspend fun backgroundRoundBody(skipIfFinishedAfterMs: Long? = null) = writeLock.withLock {
        if (batches.covered(skipIfFinishedAfterMs)) return@withLock
        provider.checkChains(reads.net.chainId)
        val est = estimatedHead()
        val plans = plans()
        val d = fullRound(
            "latest", withBlockNumber = true, plans, withFinalized = plans.any { it.awaitsFinal },
            logsTo = est?.let { it - BG_REORG_LAG }, hedge = false, mode = "background", throttleFinality = true, logsLag = BG_REORG_LAG,
        )
        val b = d.block ?: return@withLock
        visible()?.let { v -> runCatching { repoFor(v.id).putMeta(META_SYNC_HEAD, "$b:${clock.nowMs()}") } }
        val end = minOf(b, est ?: b) - BG_REORG_LAG
        if (wallets.any { (scanner.cursor(it.id) ?: end) < end }) {
            logBlocks += scanner.scan(wallets, end, logLane()).newLogs.map { it + 1 }
            fillOwedBlockTimes()
        }
    }

    private suspend fun estimatedHead(): Long? {
        lastHead?.let { (n, at) -> return n + ((clock.nowMs() - at) / BLOCK_MS).coerceAtLeast(0) }
        val v = visible() ?: return null
        val repo = repoFor(v.id)
        repo.meta(META_SYNC_HEAD)?.split(':')?.takeIf { it.size == 2 }?.let { (n, at) ->
            val nb = n.toLongOrNull()
            val atMs = at.toLongOrNull()
            if (nb != null && atMs != null) return nb + ((clock.nowMs() - atMs) / BLOCK_MS).coerceAtLeast(0)
        }
        val n = repo.lastSeenBlock() ?: return null
        val at = repo.blockTimes(reads.net.chainId, listOf(n))[n] ?: return n
        return n + ((clock.nowMs() - at) / BLOCK_MS).coerceAtLeast(0)
    }

    override suspend fun runBackgroundOnce(skipRecent: Boolean) = backgroundRound()

    private suspend fun scanLogsAfterJoinedRound() {
        batches.joinedPages {
            writeLock.withLock {
                val end = estimatedHead() ?: return@withLock
                val target = logLane().target()
                logBlocks += scanner.scan(wallets, end, LogLane { target }).newLogs.map { it + 1 }
                fillOwedBlockTimes()
            }
        }
    }

    override fun onForeground() {
        lifetime.resume({ if (blockTimesWanted.get()) requestBlockTimes() }, ::checkChains)
        val factory = wsFactory ?: return
        lifetime.subscribe(
            open = {
                val socket = ws ?: factory(logFilters()).also { s ->
                    ws = s
                    scope.launch { s.connectedTo.collect { _wsEndpoint.value = it } }
                }
                socket.setFilters(logFilters())
                socket
            },
            collect = { socket ->
                socket.events.collect { e -> runCatching { onEvent(e) }.onFailure { if (it is CancellationException) throw it } }
            },
            start = { it.start() },
        )
    }

    override fun onBackground() = lifetime.background(
        closeDelayMs, bgWindowMs, bgEveryMs,
        close = { ws?.stop(); logsLive = false },
        closed = { if (_state.value.mode == LiveMode.LIVE) _state.value = _state.value.copy(mode = LiveMode.CONNECTING) },
        cost = { roundCost() + 2 }, pass = { backgroundRoundBody() },
    )

    val inBackgroundWindow: Boolean get() = lifetime.inWindow

    val sharedLanePaused: Boolean get() = driver.paused

    override fun onNetworkBack() {
        provider.onNetworkBack()
        driver.onNetworkBack()
    }

    override fun stop() = lifetime.stop { ws?.stop() }

    companion object {
        fun create(
            reads: EthReads,
            endpoints: List<EndpointConfig>,
            dispatchRoot: () -> java.io.File,
            repoFor: (Long) -> WalletRepository,
            scope: CoroutineScope,
            onHole: suspend (Long) -> Unit = {},
            onFinality: (Long, RpcException.Finality) -> Unit = { _, _ -> },
            clock: Clock = Clock.System,
            checked: CheckedStore? = null,
            busyWallets: (suspend () -> Set<Long>)? = null,
        ): SyncEngine {
            lateinit var engine: SyncEngine
            engine = SyncEngine(
                reads, EndpointPool(endpoints, OkHttpTransport(
                    HostDispatch(dispatchRoot, scope, clock))), repoFor, scope, clock,
                checked = checked ?: CheckedStore(),
                wsFactory = { filters -> WsSession({ engine.rankedEndpoints().map { it.config } }, filters, scope = scope, random = Random.Default, clock = clock) },
                onHole = onHole,
                onFinality = onFinality,
                busyWallets = busyWallets,
            )
            return engine
        }

        const val ROUND_ALL = BatchMailbox.ROUND_ALL
        const val ROUND_REFRESH = BatchMailbox.ROUND_REFRESH

        const val BLOCK_TIMES = BatchMailbox.BLOCK_TIMES
        const val BLOCK_TIMES_MAX = 20
        val BLOCK_TIMES_RETRY_MS = longArrayOf(15_000, 60_000, 300_000)

        const val META_SYNC_HEAD = "sync_head"
        const val FULL_EVERY = 4L
        const val STALE_MS = 48_000L
        const val BG_EVERY_MS = 60_000L
        const val BG_WINDOW_MS = 300_000L
        const val BLOCK_MS = 12_000L

        const val BG_REORG_LAG = 2L

        const val HEAD_AHEAD = "head ahead of the network"

        private const val WS_SOURCE = "ws"

        const val FOLLOW_WINDOWS = 9
        const val REFRESH_TIMEOUT_MS = 20_000L

        const val P0_RESERVE = 6.0
        const val HISTORY_COST = BatchMailbox.HISTORY_COST

        const val IMPORT_LOGS_BACK = 1_000L
        const val META_LOGS_CURSOR = LogScanner.META_LOGS_CURSOR
        const val PRICE_PAIR = "ETH/USD"

    }
}
