package app.flickwallet.data.sync

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import app.flickwallet.data.store.BalanceRow
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.rpc.RpcException
import app.flickwallet.data.net.NetFailure
import kotlinx.coroutines.sync.withLock
import app.flickwallet.core.Network
import app.flickwallet.data.eth.BnbReads
import app.flickwallet.data.eth.BnbWindow
import app.flickwallet.data.eth.EvmSendReads
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.BnbNetwork
import app.flickwallet.data.model.EndpointConfig
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.rpc.OkHttpTransport
import app.flickwallet.data.send.SendService
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.HistoryProgress
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.data.store.WalletRepository

class BnbSession internal constructor(
    private val lane: BnbRpc,
    private val repoFor: (Long, String) -> WalletRepository,
    private val clock: Clock,
) : WalletReader {
    constructor(network: Network, repoFor: (Long, String) -> WalletRepository, clock: Clock, endpoints: List<EndpointConfig>) :
        this(BnbRpc(OkHttpTransport(), endpoints), repoFor, clock) {
        require(network == Network.MAINNET)
    }

    companion object { val defaults get() = BnbRpc.defaults }

    fun hosts() = lane.hosts()
    suspend fun probe() = lane.probe()

    override val jobKind = "bnb"
    override val noKeyError = "No BNB Chain address"
    override val pollMs = 30_000L
    override fun onNetworkBack() = lane.onNetworkBack()
    override suspend fun reads(wallet: WalletEntry) = wallet.address != null
    private val active = mutableMapOf<Long, BnbSync>()

    @Synchronized override fun retired(id: Long) { active.remove(id) }

    @Synchronized fun wallet(id: Long, address: String): BnbSync {
        val current = active[id]
        if (current != null && current.matches(address)) return current
        return BnbSync(repoFor(id, address), address, lane, clock).also { active[id] = it }
    }

    override suspend fun sync(wallet: WalletEntry): Long? {
        val sync = wallet(wallet.id, wallet.address ?: return null)
        try {
            val block = try {
                val height = sync.refreshBalances()
                sync.refreshPending()
                sync.refreshFinality()
                height
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) sync.unavailable()
                throw e
            }
            val history = sync.refreshAndBackfill()
            check(history.head != null && history.failedWindow == null) { "BNB Chain transfer history unavailable" }
            sync.resolveTransfers()
            return block
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: RpcException.RateLimited) {
            throw NetFailure.RateLimited(e.retryAfterMs)
        } catch (e: RpcException.Timeout) {
            throw NetFailure.Timeout(e)
        }
    }
}

class BnbChainSync(
    reader: BnbSession, entries: suspend () -> List<WalletEntry>, scope: CoroutineScope, clock: Clock, seat: ReadSeat,
) : MailboxChain(reader, entries, scope, clock, installation = seat.installation)

data class BnbHistory(
    val tokenBlocks: LongRange?,
    val head: Long?,
    val failedWindow: LongRange?,
) {
    val nativeHistoryAvailable get() = false
    val internalHistoryAvailable get() = false
    val olderGap get() = tokenBlocks?.first?.takeIf { it > 0 }?.let { 0L until it }
    val newerGap get() = head?.let { tip ->
        when {
            tokenBlocks == null -> 0L..tip
            tokenBlocks.last < tip -> (tokenBlocks.last + 1)..tip
            else -> null
        }
    }
}

class BnbSync internal constructor(
    private val repo: WalletRepository,
    private val account: String,
    private val lane: BnbRpc,
    private val clock: Clock = Clock.System,
) {
    private val scanning = Mutex()
    private val state = kotlinx.coroutines.flow.MutableStateFlow<BnbHistory?>(null)
    val history: kotlinx.coroutines.flow.StateFlow<BnbHistory?> get() = state

    internal suspend fun unavailable() {
        state.value = BnbHistory(coverage(), null, null)
    }
    private val reads = BnbReads(Network.MAINNET, account, lane::batch)
    internal fun matches(address: String) = !repo.removed && account == address && repo.address == address

    init { require(repo.address.equals(account, true)) }

    private val evm = EvmSendReads(BnbNetwork)
    private val pending = PendingApplier(evm, { repo }, clock, app.flickwallet.data.live.DropPolicy()) {}

    private val backfill = TxBackfill(evm, repo, account, lane)
    suspend fun resolveTransfers() {
        checkCurrent()
        backfill.backfillSenders(10, 1)
        backfill.backfillFees(null, 10)
    }

    private val finality = FinalityPass(evm, { repo }, clock, lane) {}

    suspend fun refreshFinality() = scanning.withLock {
        checkCurrent()
        if (repo.confirmed(AssetId.BNB.chain).isNotEmpty()) {
            finality.run(listOf(SyncWallet(repo.walletId, account)), "bnb", coverage()?.last)
        }
    }

    fun sends() = SendService(evm, lane, repo, account)

    suspend fun refreshPending() {
        checkCurrent()
        val plan = pending.plan(SyncWallet(repo.walletId, account))
        if (plan.calls.isEmpty()) return
        val answers = plan.calls.chunked(10).flatMap { lane.batch(it) }
        checkCurrent()
        pending.apply(plan, answers, lane)
    }

    internal suspend fun refreshBalances(): Long {
        checkCurrent()
        val order = checkNotNull(coroutineContext[ReadOrder])
        val block = reads.head()
        val now = clock.nowMs()
        val rows = reads.balances(block).map { (key, units) -> BalanceRow(key.assetId, units, block, now) }
        checkCurrent()
        var previous = 0L
        repo.checkStorage.commit(order, repo.walletId, block) { turn ->
            previous = repo.saveChainBalances(rows, block, turn) ?: 0L
        }
        return maxOf(block, previous)
    }

    suspend fun refreshHistory(older: Boolean = false): BnbHistory = scanning.withLock {
        readHistory(older).also { state.value = it }
    }

    internal suspend fun refreshAndBackfill(): BnbHistory = scanning.withLock {
        val latest = readHistory(older = false)
        state.value = latest
        val head = latest.head ?: return@withLock latest
        if (latest.failedWindow != null || latest.newerGap != null || latest.olderGap == null) return@withLock latest
        readHistory(older = true, knownHead = head).also { state.value = it }
    }

    private suspend fun readHistory(older: Boolean, knownHead: Long? = null): BnbHistory {
        checkCurrent()
        val prior = coverage()
        val tip = knownHead ?: try {
            reads.head()
        } catch (e: Exception) {
            if (e !is app.flickwallet.data.rpc.RpcException && e !is IllegalArgumentException &&
                e !is app.flickwallet.data.json.JsonShapeException && e !is ArithmeticException) throw e
            null
        }
        if (tip == null || (prior != null && tip < prior.last)) return BnbHistory(prior, null, null)
        val size = BnbRpc.defaults.minOf { it.logsRange }
        val range = when {
            prior == null -> maxOf(0L, tip - size + 1)..tip
            older && prior.first > 0 -> maxOf(0L, prior.first - size) until prior.first
            !older && prior.last < tip -> (prior.last + 1)..(prior.last + minOf(size, tip - prior.last))
            else -> return BnbHistory(prior, tip, null)
        }
        val result = scanLocked(range, prior)
        return BnbHistory(coverage(), tip, (result as? BnbWindow.Gap)?.blocks)
    }

    suspend fun scan(range: LongRange): BnbWindow = scanning.withLock {
        checkCurrent()
        scanLocked(range, coverage())
    }

    private suspend fun scanLocked(range: LongRange, prior: LongRange?): BnbWindow {
        require(range.first >= 0 && !range.isEmpty())
        require(prior == null || range.first - 1 <= prior.last && prior.first - 1 <= range.last)
        val window = reads.activity(range)
        checkCurrent()
        val now = clock.nowMs()
        if (window is BnbWindow.TokenLogs) {
            val rows = window.events.map { event ->
                val out = event.from.equals(account, true)
                val token = checkNotNull(BnbNetwork.asset(Network.MAINNET, BnbNetwork.CHAIN_ID, event.token))
                TxRow(hash = event.txHash.lowercase(), logIndex = event.logIndex,
                    direction = if (out) Direction.OUT else Direction.IN, asset = token.assetId,
                    counterparty = if (out) event.to else event.from, amount = event.amount,
                    status = TxStatus.CONFIRMED, block = event.blockNumber, blockHash = event.blockHash,
                    blockTime = event.blockTime, createdAt = now, updatedAt = now)
            }
            repo.insertHistory(rows)
            checkCurrent()
            repo.saveProgress(HistoryProgress(SOURCE, TOKENS, lowBlock = minOf(prior?.first ?: range.first, range.first),
                topBlock = maxOf(prior?.last ?: range.last, range.last)), now)
        }
        return window
    }

    suspend fun coverage(): LongRange? {
        val p = repo.progress(SOURCE, TOKENS) ?: return null
        return (p.lowBlock ?: return null)..(p.topBlock ?: return null)
    }

    private fun checkCurrent() = check(!repo.removed && repo.address.equals(account, true))

    internal companion object {
        const val SOURCE = "bnb:56"
        const val TOKENS = "binance-peg-transfers"
    }
}
