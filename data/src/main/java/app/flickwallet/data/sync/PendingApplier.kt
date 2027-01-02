package app.flickwallet.data.sync

import app.flickwallet.core.CoreFailure
import app.flickwallet.data.eth.EthParse
import app.flickwallet.data.eth.EvmSendReads
import app.flickwallet.data.eth.Receipt
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.live.DropPolicy
import app.flickwallet.data.live.DropRules
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.Hex
import app.flickwallet.data.rpc.BroadcastResult
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.rpc.RpcCall
import app.flickwallet.data.rpc.RpcResult
import app.flickwallet.data.send.BroadcastGuard
import app.flickwallet.data.send.Rebroadcast
import app.flickwallet.data.send.TxMoves
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.data.store.WalletRepository

import app.flickwallet.data.send.CheckedTx
internal class PendingPlan private constructor(
    private val owner: PendingApplier,
    private val target: WalletRepository,
    val walletId: Long,
    val address: String,
    inFlight: List<TxRow>,
    superseded: List<TxRow>,
    rejected: List<TxRow>,
    val awaitsFinal: Boolean,
    calls: List<RpcCall>,
    dead: List<TxRow> = emptyList(),
) {
    private fun snapshot(rows: List<TxRow>) = rows.map { it.copy(raw = it.raw?.copyOf()) }
    private val active = snapshot(inFlight)
    private val replaced = snapshot(superseded)
    private val refused = snapshot(rejected)
    private val dormant = snapshot(dead)
    val inFlight get() = snapshot(active)
    val superseded get() = snapshot(replaced)
    val rejected get() = snapshot(refused)
    val dead get() = snapshot(dormant)
    val calls: List<RpcCall> = java.util.Collections.unmodifiableList(ArrayList(calls))
    private var used = false

    @Synchronized fun claim(applier: PendingApplier, answers: Int): WalletRepository {
        check(owner === applier && !used && answers == calls.size)
        check(target.walletId == walletId && !target.removed && target.address.equals(address, true))
        used = true
        return target
    }

    val needNonce: Boolean get() = inFlight.any { it.nonce != null } || rejected.isNotEmpty() || superseded.isNotEmpty() || dead.isNotEmpty()

    val hasCalls: Boolean get() = inFlight.isNotEmpty() || superseded.isNotEmpty() || rejected.isNotEmpty()

    internal val txAt: Int get() = inFlight.size + superseded.size + rejected.size
    internal val deadAt: Int get() = txAt + inFlight.size
    internal val nonceAt: Int get() = if (needNonce) deadAt + if (dead.isEmpty()) 0 else dead.size + 1 else -1

    companion object {
        suspend fun load(owner: PendingApplier, wallet: SyncWallet, repo: WalletRepository, reads: EvmSendReads): PendingPlan {
            val watched = repo.watched(reads.net.native.chain)
            val inFlight = watched.filter { it.status.inFlight }
            val superseded = repo.supersededWatch(reads.net.native.chain)
            val rejected = repo.rejectedWatch(reads.net.native.chain)
            val watchedNow = superseded.mapTo(HashSet()) { it.hash }
            val dead = repo.deadWatch(chain = reads.net.native.chain).filter { it.hash !in watchedNow }
            val calls = ArrayList<RpcCall>()
            (inFlight + superseded + rejected).forEach { calls += reads.receiptCall(it.hash) }
            inFlight.forEach { calls += reads.transactionCall(it.hash) }
            if (dead.isNotEmpty()) {
                dead.forEach { calls += reads.receiptCall(it.hash) }
                calls += reads.nonceCall(wallet.address, "finalized")
            }
            val needNonce = inFlight.any { it.nonce != null } || rejected.isNotEmpty() || superseded.isNotEmpty() || dead.isNotEmpty()
            if (needNonce) calls += reads.nonceCall(wallet.address, "latest")
            return PendingPlan(owner, repo, wallet.id, wallet.address, inFlight, superseded, rejected, repo.confirmed(reads.net.native.chain).isNotEmpty(), calls.toList(), dead)
        }
    }
}

internal class PendingApplier(
    private val reads: EvmSendReads,
    private val repoFor: (Long) -> WalletRepository,
    private val clock: Clock,
    private val dropPolicy: DropPolicy = DropPolicy(),
    private val onUntimed: () -> Unit = {},
) {
    private val checks = java.util.concurrent.ConcurrentHashMap<Pair<Long, String>, Pair<PendingCheck, LaneRef>>()

    private fun checkFor(walletId: Long, account: String, lane: RpcLane): PendingCheck {
        val (check, ref) = checks.getOrPut(walletId to account.lowercase()) {
            val repo = repoFor(walletId)
            val ref = LaneRef(lane)
            PendingCheck(
                reads, ref, repo, account, clock, dropPolicy,
                { tx, v, r, only -> applyMined(repo, account, tx, v, r, only) },
                { tx -> rebroadcast(repo, account, tx, ref) },
            ) to ref
        }
        ref.lane = lane
        return check
    }

    private class LaneRef(@Volatile var lane: RpcLane) : RpcLane {
        override suspend fun batch(calls: List<RpcCall>) = lane.batch(calls)
        override suspend fun broadcast(tx: CheckedTx) = lane.broadcast(tx)
        override suspend fun batchEach(calls: List<RpcCall>) = lane.batchEach(calls)
        override suspend fun broadcastAnswers(tx: CheckedTx) = lane.broadcastAnswers(tx)
        override fun configuredCount() = lane.configuredCount()
    }

    fun forget(walletId: Long) {
        checks.keys.removeAll { it.first == walletId }
    }

    suspend fun plan(wallet: SyncWallet) = PendingPlan.load(this, wallet, repoFor(wallet.id), reads)

    suspend fun apply(plan: PendingPlan, results: List<RpcResult>, lane: RpcLane) {
        val repo = plan.claim(this, results.size)
        val account = plan.address
        val pending = checkFor(plan.walletId, account, lane)
        val chainNonce = if (plan.nonceAt >= 0) DropRules.nonce(results[plan.nonceAt]) else null
        plan.inFlight.forEachIndexed { i, tx ->
            applyReceipt(repo, account, pending, tx, results[i], chainNonce, results[plan.txAt + i], plan.inFlight)
        }
        plan.superseded.forEachIndexed { i, old -> applySupersededReceipt(repo, account, old, results[plan.inFlight.size + i]) }
        if (plan.rejected.isNotEmpty()) {
            val base = plan.inFlight.size + plan.superseded.size
            val open = plan.rejected.filterIndexed { i, tx -> !applyRejectedReceipt(repo, account, tx, results[base + i], chainNonce, lane) }
            if (chainNonce != null) repo.raiseRejectedHorizon(minOf(chainNonce, open.minOfOrNull { it.nonce!! } ?: chainNonce), reads.net.native.chain)
        }
        if (plan.dead.isNotEmpty()) {
            pending.revive(
                plan.dead, results.subList(plan.deadAt, plan.deadAt + plan.dead.size + 1), chainNonce,
                repo.watched(reads.net.native.chain).filter { it.status.inFlight }, plan.superseded.mapNotNull { it.nonce },
            )
        }
    }

    private suspend fun applyReceipt(
        repo: WalletRepository, account: String, pending: PendingCheck, tx: TxRow, result: RpcResult,
        chainNonce: Long?, known: RpcResult?, inFlight: List<TxRow>,
    ) {
        if (result !is RpcResult.Ok) return
        val value = result.value
        val receipt = if (value.isNull) null else runCatching { EthParse.receipt(value) }.getOrNull() ?: return
        if (receipt == null) {
            pending.noReceipt(tx, chainNonce, known, inFlight)
            return
        }
        applyMined(repo, account, tx, value, receipt, null)
        pending.forget(tx.hash)
    }

    private suspend fun applyMined(repo: WalletRepository, account: String, tx: TxRow, value: JsonValue, receipt: Receipt, onlyFrom: Set<TxStatus>?) {
        val now = clock.nowMs()
        val ok = receipt.success && (tx.asset == reads.net.native || hasMatchingTransfer(account, value, tx))
        val moved = repo.updateStatus(
            tx.hash, if (ok) TxStatus.CONFIRMED else TxStatus.FAILED, now,
            block = receipt.blockNumber, blockHash = receipt.blockHash, fee = receipt.fee,
            error = if (ok) null else if (!receipt.success) "reverted" else "no transfer log",
            onlyFrom = onlyFrom,
        )
        if (moved && tx.nonce != null) repo.replaceNonceSiblings(tx.hash, tx.nonce, now, reads.net.native.chain)
        if (moved) askTime(repo, receipt.blockNumber)
    }

    private suspend fun askTime(repo: WalletRepository, block: Long) {
        if (repo.blockTimes(reads.net.chainId, listOf(block)).isEmpty()) runCatching { onUntimed() }
    }

    private suspend fun confirmedReplaced(account: String, tx: TxRow, lane: RpcLane): Boolean {
        val r = runCatching {
            lane.batch(listOf(reads.receiptCall(tx.hash), reads.transactionCall(tx.hash), reads.nonceCall(account, "latest")))
        }.getOrNull() ?: return false
        val receipt = r[0].okValue() ?: return false
        val known = r[1].okValue() ?: return false
        val nonce = r[2].okValue()?.stringOrNull?.let(Hex::quantityLong) ?: return false
        return receipt.isNull && known.isNull && nonce > (tx.nonce ?: return false)
    }

    private suspend fun applyRejectedReceipt(repo: WalletRepository, account: String, tx: TxRow, result: RpcResult, chainNonce: Long?, lane: RpcLane): Boolean {
        val value = result.okValue() ?: return false
        if (value.isNull) {
            return chainNonce != null && chainNonce > tx.nonce!! && confirmedReplaced(account, tx, lane)
        }
        val receipt = runCatching { EthParse.receipt(value) }.getOrNull() ?: return false
        val ok = receipt.success && (tx.asset == reads.net.native || hasMatchingTransfer(account, value, tx))
        repo.updateStatus(
            tx.hash, if (ok) TxStatus.CONFIRMED else TxStatus.FAILED, clock.nowMs(),
            block = receipt.blockNumber, blockHash = receipt.blockHash, fee = receipt.fee,
            error = if (ok) null else if (!receipt.success) "reverted" else "no transfer log",
            onlyFrom = TxMoves.REJECTED_RECEIPT_FROM,
        )
        askTime(repo, receipt.blockNumber)
        tx.nonce?.let { repo.replaceNonceSiblings(tx.hash, it, clock.nowMs(), reads.net.native.chain) }
        return true
    }

    private suspend fun applySupersededReceipt(repo: WalletRepository, account: String, old: TxRow, result: RpcResult) {
        val value = result.okValue()?.takeIf { !it.isNull } ?: return
        val receipt = runCatching { EthParse.receipt(value) }.getOrNull() ?: return
        val now = clock.nowMs()
        val ok = receipt.success && (old.asset == reads.net.native || hasMatchingTransfer(account, value, old))
        repo.updateStatus(old.hash, if (ok) TxStatus.CONFIRMED else TxStatus.FAILED, now, block = receipt.blockNumber, blockHash = receipt.blockHash, fee = receipt.fee)
        askTime(repo, receipt.blockNumber)
        if (old.nonce != null) repo.replaceNonceSiblings(old.hash, old.nonce, now, reads.net.native.chain) else old.replacedBy?.let { repo.updateStatus(it, TxStatus.REPLACED, now) }
    }

    private fun hasMatchingTransfer(account: String, receipt: JsonValue, tx: TxRow): Boolean {
        val token = reads.net.tokenContract(tx.asset) ?: return false
        return receipt["logs"].arr.any { log ->
            val ev = runCatching { EthParse.transfer(log) }.getOrNull() ?: return@any false
            ev.token.equals(token, true) && ev.from.equals(account, true) &&
                ev.to.equals(tx.counterparty, true) && ev.amount == tx.amount
        }
    }

    private suspend fun rebroadcast(repo: WalletRepository, account: String, tx: TxRow, lane: RpcLane) {
        val open = TxMoves.UNSENT
        val ready = Rebroadcast.check(
            reread = { repo.ownSend(tx.hash) }, open = open,
            verify = { BroadcastGuard.check(reads.net, account, it) },
            reject = { repo.updateStatus(it.hash, TxStatus.REJECTED, clock.nowMs(), error = BroadcastGuard.MISMATCH_ERROR, onlyFrom = TxMoves.MISMATCH_FROM) },
        ) as? Rebroadcast.Check.Ready ?: return
        val row = ready.row
        when (lane.broadcast(ready.tx)) {
            is BroadcastResult.Accepted -> repo.updateStatus(row.hash, TxStatus.PENDING, clock.nowMs(), onlyFrom = open)
            is BroadcastResult.Rejected, BroadcastResult.NoAnswer -> if (row.status == TxStatus.SIGNED) repo.updateStatus(row.hash, TxStatus.UNSEEN, clock.nowMs(), onlyFrom = open)
        }
    }

    private fun RpcResult.okValue(): JsonValue? = (this as? RpcResult.Ok)?.value
}
