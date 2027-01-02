package app.flickwallet.data.chain.tron

import app.flickwallet.data.protocol.TronProfile
import app.flickwallet.data.protocol.TronProtocol
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.flickwallet.core.CoreFailure
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.net.NetFailure
import app.flickwallet.data.rpc.BroadcastResult
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.send.CheckedTx
import app.flickwallet.data.send.OwnSends
import app.flickwallet.data.send.PendingProbe
import app.flickwallet.data.send.PendingTracker
import app.flickwallet.data.send.Rebroadcast
import app.flickwallet.data.send.TxMoves
import app.flickwallet.data.send.TxVerdict
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletRepository
import app.flickwallet.data.store.WalletRepository.TronSave
import app.flickwallet.data.sync.ReadMailbox
import app.flickwallet.data.sync.Disposition
import app.flickwallet.data.sync.Target
import app.flickwallet.data.sync.ReadOrder
import app.flickwallet.data.sync.commit

import app.flickwallet.core.ChainKind
import app.flickwallet.core.Network
import app.flickwallet.core.Signed
import app.flickwallet.data.assembly.ReadInstallation
import app.flickwallet.data.history.HistorySkips
import app.flickwallet.data.send.PlanExpired
import app.flickwallet.data.store.WalletGroups
class TronSync internal constructor(
    private val store: Store,
    val providers: TronProviders,
    private val address: suspend (walletId: Long) -> String?,
    private val clock: Clock,
    internal val installation: ReadInstallation,
    private val keyed: Boolean = false,
) {
    init { providers.bind(store, keyed) }
    @Volatile private lateinit var mailbox: ReadMailbox

    @Synchronized internal fun bind(owner: ReadMailbox) {
        check(!::mailbox.isInitialized)
        mailbox = owner
    }

    internal fun retire(id: Long) {
        _resources.update { it - id }
        _activated.update { it - id }
    }

    internal fun authority(id: Long) = mailbox.authority(id)

    internal fun reserveFee(id: Long) = synchronized(mailbox) {
        val order = authority(id)
        Fee.reserve(this, id, order, mailbox.fee(id))
    }

    enum class Asset(val id: AssetId) { TRX(AssetId.TRX), USDT(AssetId.USDT_TRON) }

    class Fee private constructor(
        private val tron: TronSync, private val id: Long, private val order: ReadOrder,
        private val complete: (String?) -> Unit,
    ) {
        suspend fun load(asset: Asset, to: String, online: () -> Boolean): TronSendInputs {
            try {
                return WalletRead.quote(tron, id, asset, to, order).also { complete(null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (online()) complete(e.message ?: e.javaClass.simpleName)
                throw e
            }
        }

        internal companion object {
            fun reserve(tron: TronSync, id: Long, order: ReadOrder, complete: (String?) -> Unit) = Fee(tron, id, order, complete)
        }
    }

    private val net = providers.net
    private val locks = ConcurrentHashMap<Long, Mutex>()
    private fun lockOf(id: Long) = locks.getOrPut(id) { Mutex() }

    private val _resources = MutableStateFlow<Map<Long, TronResources>>(emptyMap())

    val resources: StateFlow<Map<Long, TronResources>> = _resources

    private val _activated = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    val activated: StateFlow<Map<Long, Boolean>> = _activated

    suspend fun tronAddress(walletId: Long): String? = address(walletId)

    fun repository(walletId: Long, tron: String): WalletRepository = WalletRepository(store, walletId).also { it.address = tron }

    fun onNetworkBack() = providers.onNetworkBack()

    internal suspend fun signingAccount(plan: TronSendPlan): WalletRepository {
        val target = account(plan.walletId) ?: throw PlanExpired()
        if (target.address != plan.from || target.tronIndex?.let { it != plan.accountIndex } == true) {
            throw CoreFailure.SignedTxMismatch("account")
        }
        return target
    }

    private suspend fun account(id: Long): WalletRepository? {
        val key = if (keyed) WalletGroups(store).keys(id)[ChainKind.TRON]
            ?: return null else null
        val from = key?.address ?: address(id) ?: return null
        return WalletRepository(store, id, tronAccount = from, tronIndex = key?.index)
    }

    suspend fun sync(entry: WalletEntry) = WalletRead.sync(this, entry)

    internal class WalletRead private constructor(val repo: WalletRepository, val order: ReadOrder) {
        suspend fun finishQuote(latest: TronProviders.Evidence) {
            val admission = repo.resolveTron(latest)
            if (!order.current()) throw CancellationException("retired quote")
            latest.requireLatest()
            if (admission != TronSave.WRITTEN) throw NetFailure.Malformed("Tron head behind stored balance")
        }

        companion object {
            suspend fun sync(tron: TronSync, entry: WalletEntry): Long? = with(tron) {
                suspend fun registered(order: ReadOrder): Long? {
                    val repo = account(entry.id) ?: return null
                    return read(entry, WalletRead(repo, order))
                }
                val existing = kotlin.coroutines.coroutineContext[ReadOrder]
                if (existing != null && existing.belongsTo(mailbox, entry.id, needsBalance = true)) registered(existing)
                else kotlinx.coroutines.coroutineScope { mailbox.direct(Target(entry.id, entry.address), ::registered) }
            }

            suspend fun quote(tron: TronSync, id: Long, asset: Asset, to: String, order: ReadOrder) = with(tron) {
                withContext(order) {
                    if (!order.current()) throw CancellationException("retired quote")
                    val repo = account(id) ?: throw IllegalStateException("no Tron key")
                    providers.quote(WalletRead(repo, order), to, asset.id)
                }
            }
        }
    }

    private suspend fun read(entry: WalletEntry, read: WalletRead): Long? {
        val order = read.order
        val repo = read.repo
        val tron = repo.address
        var sawStaleHead = false
        suspend fun balance() = providers.balance(read, { sawStaleHead = true }) { head ->
            val resources = head.resources
            lockOf(entry.id).withLock {
                if (!order.maySave()) return@withLock null
                val result = store.commit(head)
                if (!order.current() || result != Disposition.WRITTEN) return@withLock null
                order.publish {
                    if (resources != null) _resources.update { it + (entry.id to resources) }
                    _activated.update { it + (entry.id to head.account.activated) }
                }
                head.number
            }
        }
        var balanceFailure: NetFailure? = null
        val savedHead = try {
            balance()
        } catch (e: NetFailure) {
            if (!sawStaleHead) throw e
            balanceFailure = e
            null
        }
        val (pages, historyFailure) = history(tron)
        var skipFailure: NetFailure? = null
        lockOf(entry.id).withLock {
            if (!order.current()) return@withLock
            if (!recordSkips(repo, net.network, pages, clock.nowMs())) skipFailure = NetFailure.Malformed("history: skip records full")
            if (pages.isNotEmpty()) repo.mergeTransfers(pages)
            pendingRound(read)
        }
        (balanceFailure ?: historyFailure ?: skipFailure)?.let { throw it }
        return savedHead
    }

    class Transfers private constructor(
        internal val rows: List<TxRow>,
        internal val asset: AssetId,
        internal val skips: Map<String, String>,
        internal val skippedTxids: Set<String>,
        internal val solidMs: Long? = null,
        internal val coversMs: LongRange? = null,
    ) {
        internal companion object {
            fun skippedTxid(id: String): String? = id.take(64).takeIf { TronJson.TXID.matches(it) && (id.length == 64 || id[64] == '-') }

            fun page(page: TronPage, asset: AssetId, address: String, now: Long, stream: String, cursor: String?, solidMs: Long? = null) =
                Transfers(
                    page.items.mapNotNull { t ->
                        val pending = solidMs != null && t.timestampMs > solidMs
                        if (pending && !t.ok) null else row(t, asset, address, now)?.let { if (pending) it.copy(status = TxStatus.PENDING) else it }
                    },
                    asset,
                    page.skipped.associate { it.id to "stream=$stream index=${it.index} cursor=${cursor.orEmpty()}" + if (solidMs != null) " unsolidified" else "" },
                    page.skipped.mapNotNull { skippedTxid(it.id) }.toSet(),
                    solidMs,
                    page.items.takeIf { l -> l.isNotEmpty() && page.skipped.all { skippedTxid(it.id) != null } }?.let { l ->
                        (if (page.next == null) Long.MIN_VALUE else l.minOf { it.timestampMs })..l.maxOf { it.timestampMs }
                    },
                )
        }
    }

    private suspend fun history(tron: String): Pair<List<Transfers>, Throwable?> {
        if (!providers.hasHistory) return emptyList<Transfers>() to null
        val now = clock.nowMs()
        val out = ArrayList<Transfers>()
        var error: Throwable? = null
        fun failed(e: Throwable) {
            if (e is CancellationException) throw e
            if (error == null) error = e
        }
        val solidMs = try {
            providers.solidTimeMs()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        suspend fun read(token: Boolean) = if (solidMs != null) providers.newest(tron, token) else providers.page(tron, null, token)
        runCatching { read(token = false) }.onFailure(::failed).getOrNull()?.let { p -> out += Transfers.page(p, AssetId.TRX, tron, now, TronProtocol.NATIVE_STREAM, null, solidMs) }
        runCatching { read(token = true) }.onFailure(::failed).getOrNull()?.let { p -> out += Transfers.page(p, AssetId.USDT_TRON, tron, now, TronProtocol.TOKEN_STREAM, null, solidMs) }
        return out to error
    }


    private val feeTried: MutableSet<String> = ConcurrentHashMap.newKeySet()

    suspend fun backfillFee(walletId: Long, txid: String) {
        if (kotlin.coroutines.coroutineContext[ReadOrder]?.belongsTo(mailbox, walletId, needsBalance = false) != true) {
            val order = authority(walletId)
            if (order.current()) withContext(order) { backfillFee(walletId, txid) }
            return
        }
        if (kotlin.coroutines.coroutineContext[ReadOrder]?.current() != true) return
        val tron = address(walletId) ?: return
        val repo = repository(walletId, tron)
        val row = repo.feeMissing(FEE_ROWS).firstOrNull { it.hash == txid && it.asset.chain == ChainKind.TRON } ?: return
        kotlin.coroutines.coroutineContext[ReadOrder]?.requireActive()
        if (!TronJson.TXID.matches(txid) || !feeTried.add(txid)) return
        try {
            if (row.asset != AssetId.TRX && !row.signedHere) {
                val owner = when (val known = row.txSender) {
                    null -> signerCall(txid, foreground = true)?.let { recordSigner(repo, tron, row, it) } ?: return
                    UNPROVEN -> return
                    else -> known
                }
                if (owner != tron) {
                    repo.markNotSender(txid, ChainKind.TRON)
                    return
                }
            }
            val info = providers.fee(txid)
            if (info != null && info.feeSun >= 0) repo.setFee(txid, BigInteger.valueOf(info.feeSun), ChainKind.TRON)
        } catch (e: CancellationException) {
            throw e
        } catch (_: NetFailure) {
        }
    }

    private val senderTries = ConcurrentHashMap<String, Int>()

    private val senderPasses = ConcurrentHashMap<Long, Mutex>()

    suspend fun backfillSenders(walletId: Long, max: Int = SENDER_ROWS, wait: Boolean = false) {
        if (kotlin.coroutines.coroutineContext[ReadOrder]?.belongsTo(mailbox, walletId, needsBalance = false) != true) {
            val order = authority(walletId)
            if (order.current()) withContext(order) { backfillSenders(walletId, max, wait) }
            return
        }
        if (kotlin.coroutines.coroutineContext[ReadOrder]?.current() != true) return
        val pass = senderPasses.getOrPut(walletId) { Mutex() }
        if (wait) pass.lock() else if (!pass.tryLock()) return
        try {
            val tron = address(walletId) ?: return
            val repo = repository(walletId, tron)
            val spent = senderTries.filterValues { it >= SENDER_TRIES }.keys
            for (row in repo.sendersMissing(ChainKind.TRON, max, spent)) {
                kotlin.coroutines.coroutineContext[ReadOrder]?.requireActive()
                if (row.hash in spent || !TronJson.TXID.matches(row.hash)) continue
                val call = try {
                    signerCall(row.hash)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: NetFailure.Malformed) {
                    senderTries.merge(row.hash, 1, Int::plus)
                    continue
                } catch (_: NetFailure) {
                    return
                }
                kotlin.coroutines.coroutineContext[ReadOrder]?.requireActive()
                if (call == null) senderTries.merge(row.hash, 1, Int::plus) else recordSigner(repo, tron, row, call)
            }
        } finally {
            pass.unlock()
        }
    }

    private val signerCalls = ConcurrentHashMap<String, SignerAsk>()

    private class SignerAsk(@Volatile var foreground: Boolean) {
        val answer = kotlinx.coroutines.CompletableDeferred<TronTxCall?>()
    }

    private suspend fun signerCall(txid: String, foreground: Boolean = false): TronTxCall? {
        while (true) {
            val mine = SignerAsk(foreground)
            val held = signerCalls.putIfAbsent(txid, mine)
            if (held != null) {
                if (foreground) held.foreground = true
                try {
                    return held.answer.await()
                } catch (e: CancellationException) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    continue
                }
            }
            try {
                if (signerCalls.size > SIGNER_CALLS) signerCalls.entries.removeIf { it.value !== mine && it.value.answer.isCompleted }
                val call = providers.signer(txid) { mine.foreground }
                if (call == null) signerCalls.remove(txid, mine)
                mine.answer.complete(call)
                return call
            } catch (e: Throwable) {
                signerCalls.remove(txid, mine)
                mine.answer.completeExceptionally(e)
                throw e
            }
        }
    }

    private suspend fun recordSigner(repo: WalletRepository, tron: String, row: TxRow, call: TronTxCall): String? {
        if (call.owner != tron) {
            repo.setTxSender(row, call.owner)
            repo.markNotSender(row.hash, ChainKind.TRON)
            return call.owner
        }
        val borne = when (row.asset) {
            AssetId.TRX -> call.contract == null && call.to != null && call.to == row.counterparty && call.amount == row.amount
            else -> {
                val to = row.counterparty?.let { runCatching { TronAddress.abiWord(it) }.getOrNull() }
                TronProtocol.tokenTransfer(call.contract, net.usdt, call.data, to, row.amount)
            }
        }
        repo.setTxSender(row, if (borne) tron else UNPROVEN)
        return if (borne) tron else null
    }

    private suspend fun pendingRound(read: WalletRead) {
        PendingTracker(TronProbe(read), TronPending(read.repo)).run()
    }

    private inner class TronProbe(private val read: WalletRead) : PendingProbe {
        private val repo get() = read.repo
        override suspend fun watched(): List<TxRow> {
            val now = clock.nowMs()
            return repo.activity(WATCH_ROWS).filter { r ->
                r.asset.chain == ChainKind.TRON && r.direction == Direction.OUT && r.logIndex == -1L && r.raw != null && when (r.status) {
                    in TxMoves.IN_FLIGHT, TxStatus.CONFIRMED -> true
                    TxStatus.REJECTED, TxStatus.EXPIRED -> now - r.updatedAt < ENDED_WATCH_MS
                    else -> false
                }
            }
        }

        override suspend fun check(rows: List<TxRow>): Map<String, TxVerdict> {
            val out = HashMap<String, TxVerdict>()
            for (row in rows) {
                providers.pending(read, row)?.let { out[row.hash] = it }
            }
            return out
        }
    }

    private inner class TronPending(private val repo: WalletRepository) : PendingTracker.Chain {
        override suspend fun included(row: TxRow, verdict: TxVerdict) {
            if (verdict !is TxVerdict.Included) return
            val status = when {
                !verdict.ok -> TxStatus.FAILED
                verdict.final -> TxStatus.FINAL
                else -> TxStatus.CONFIRMED
            }
            if (row.status == TxStatus.FINAL || (row.status == status && row.block == verdict.height)) return
            repo.setOwnIncluded(row.hash, status, verdict.height, verdict.timeMs, verdict.fee ?: BigInteger.ZERO, verdict.error, clock.nowMs())
        }

        override suspend fun expired(row: TxRow, verdict: TxVerdict.Expired) {
            (verdict as? TronProviders.Expiry)?.commit()
        }

        private val own = ownSends(repo)

        override suspend fun recheck(row: TxRow) = own.recheck(row)

        override suspend fun resend(check: Rebroadcast.Check.Ready) {
            own.broadcast(check.tx, UNANSWERED)
        }
    }

    private fun ownSends(repo: WalletRepository) = providers.ownSends(repo)

    private suspend fun storeSigned(review: TronSendAdapter.SignedReview) {
        val plan = review.plan
        val walletId = plan.walletId
        val order = plan.reference?.wallet?.order ?: authority(walletId)
        withContext(order) {
            lockOf(walletId).withLock {
                review.account.storeReview(review, clock.nowMs())
            }
        }
    }

    suspend fun checked(walletId: Long, txid: String, signed: Signed?): CheckedTx? {
        val tron = address(walletId) ?: throw CoreFailure.SignedTxMismatch("account")
        val repo = repository(walletId, tron)
        return ownSends(repo).checked(txid, signed)
    }

    internal suspend fun broadcast(tx: CheckedTx): BroadcastResult {
        val repo = checkNotNull(tx.destination).target(providers)
        return lockOf(repo.walletId).withLock { ownSends(repo).broadcast(tx, UNANSWERED) }
    }

    companion object {
        internal suspend fun persist(review: TronSendAdapter.SignedReview) = review.session.storeSigned(review)

        internal suspend fun recordSkips(repo: WalletRepository, network: Network, pages: List<Transfers>, now: Long): Boolean =
            pages.all { p ->
                p.skips.all { (id, context) -> HistorySkips.record(repo, ChainKind.TRON, network, id, HistorySkips.Reason.UNREADABLE, now, context) }
            }

        internal fun row(t: TronTransfer, asset: AssetId, own: String, now: Long): TxRow? {
            val out = t.from == own
            if (!out && t.to != own) return null
            return TxRow(
                hash = t.txid, logIndex = HISTORY_LOG_INDEX, direction = if (out) Direction.OUT else Direction.IN, asset = asset,
                counterparty = if (out) t.to else t.from, amount = t.amount,
                status = if (t.ok) TxStatus.FINAL else TxStatus.FAILED,
                block = t.blockNumber, blockTime = t.timestampMs, createdAt = now, updatedAt = now,
                fee = if (out) t.feeSun?.let(BigInteger::valueOf) else null,
            )
        }

        const val HISTORY_LOG_INDEX = -2L

        const val SIGNER_CALLS = TronProfile.SIGNER_CALLS

        const val SENDER_ROWS = TronProfile.SENDER_ROWS

        const val SENDER_TRIES = TronProfile.SENDER_TRIES

        const val UNPROVEN = ""

        private const val FEE_ROWS = TronProfile.FEE_ROWS

        const val NEGATIVE_NEEDS = TronProfile.NEGATIVE_NEEDS

        private val UNANSWERED = OwnSends.Unanswered(TxMoves.NO_ANSWER_FROM, withError = false)

        const val EXPIRY_MARGIN_MS = TronProfile.EXPIRY_MARGIN_MS

        const val ENDED_WATCH_MS = TronProfile.ENDED_WATCH_MS

        private const val WATCH_ROWS = TronProfile.WATCH_ROWS
    }
}
