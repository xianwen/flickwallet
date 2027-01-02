package app.flickwallet.data.sync

import app.flickwallet.core.CoreFailure
import app.flickwallet.data.eth.EthParse
import app.flickwallet.data.eth.EvmSendReads
import app.flickwallet.data.eth.Receipt
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.model.Hex
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.live.DropPolicy
import app.flickwallet.data.live.DropRules
import app.flickwallet.data.rpc.RpcResult
import app.flickwallet.data.send.BroadcastGuard
import app.flickwallet.data.send.Rebroadcast
import app.flickwallet.data.send.TxMoves
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.data.store.WalletRepository

import app.flickwallet.core.FlickCore
internal class PendingCheck(
    private val reads: EvmSendReads,
    private val lane: RpcLane,
    private val repo: WalletRepository,
    private val account: String,
    private val clock: Clock,
    private val policy: DropPolicy,
    private val applyMined: suspend (TxRow, JsonValue, Receipt, Set<TxStatus>?) -> Unit,
    private val rebroadcast: suspend (TxRow) -> Unit,
) {
    private val dropChecked = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private val replacedSeen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun forget(hash: String) {
        dropChecked.remove(hash)
        replacedSeen.remove(hash)
    }

    suspend fun noReceipt(tx: TxRow, chainNonce: Long?, known: RpcResult?, inFlight: List<TxRow>) {
        val route = DropRules.route(tx.nonce, chainNonce, DropRules.known(known), dropChecked[tx.hash], clock.nowMs(), policy)
        if (route != DropRules.Route.REPLACED_CHECK) replacedSeen.remove(tx.hash)
        when (route) {
            DropRules.Route.REPLACED_CHECK -> replacedCheck(tx)
            DropRules.Route.KNOWN -> {
                if (tx.unknownChecks != 0 || tx.unknownMs != 0L || tx.unknownAt != null) repo.saveStreak(tx.hash, 0, 0, null)
                if (tx.status == TxStatus.UNSEEN || tx.status == TxStatus.SIGNED) rebroadcast(tx)
            }
            DropRules.Route.DROP_CHECK -> dropCheck(tx, inFlight)
            DropRules.Route.AS_TODAY -> if (tx.status == TxStatus.UNSEEN || tx.status == TxStatus.SIGNED) rebroadcast(tx)
        }
    }

    private fun checkCalls(tx: TxRow) = listOf(reads.receiptCall(tx.hash), reads.transactionCall(tx.hash), reads.nonceCall(account, "latest"))

    private suspend fun askEveryEndpoint(tx: TxRow): List<DropRules.Answer> =
        runCatching { lane.batchEach(checkCalls(tx)) }.getOrDefault(emptyList()).map(DropRules::answer)

    private suspend fun applyAnswerReceipt(tx: TxRow, a: DropRules.Answer) {
        val value = (a as? DropRules.Answer.Mined)?.receipt ?: return
        EthParse.receipt(value)?.let { applyMined(tx, value, it, null) }
    }

    private suspend fun replacedCheck(tx: TxRow) {
        val nonce = tx.nonce ?: return
        val answers = askEveryEndpoint(tx)
        when (val step = DropRules.replaced(answers.map { DropRules.seen(it, nonce) }, tx.hash in replacedSeen)) {
            is DropRules.ReplacedStep.Mined -> applyAnswerReceipt(tx, answers[step.index])
            DropRules.ReplacedStep.Replace -> {
                replacedSeen.remove(tx.hash)
                repo.updateStatus(tx.hash, TxStatus.REPLACED, clock.nowMs(), onlyFrom = TxMoves.REPLACE_FROM)
            }
            DropRules.ReplacedStep.Remember -> replacedSeen.add(tx.hash)
            DropRules.ReplacedStep.Forget -> replacedSeen.remove(tx.hash)
        }
    }

    private suspend fun dropCheck(tx: TxRow, inFlight: List<TxRow>) {
        val nonce = tx.nonce ?: return
        val now = clock.nowMs()
        dropChecked[tx.hash] = now
        val answers = askEveryEndpoint(tx)
        val verdict = DropRules.verdict(answers.map { DropRules.seen(it, nonce) }, DropRules.quorum(lane.configuredCount()))
        if (verdict is DropRules.Verdict.Mined) {
            applyAnswerReceipt(tx, answers[verdict.index])
            return
        }
        val before = DropRules.Streak(tx.unknownChecks, tx.unknownMs, tx.unknownAt)
        if (DropRules.dropNow(before, verdict, inFlight.any { (it.nonce ?: -1) > nonce }, now, policy) &&
            repo.markDropped(tx.hash, now, before.checks, before.ms, reads.net.native.chain)
        ) {
            return
        }
        val resend = if (verdict == DropRules.Verdict.UnknownEverywhere || verdict == DropRules.Verdict.NoVerdict) resend(tx) else null
        val after = DropRules.step(before, verdict, resend, now, policy)
        if (after != before) repo.saveStreak(tx.hash, after.checks, after.ms, after.at)
    }

    private suspend fun resend(tx: TxRow): DropRules.Resend? {
        val ready = Rebroadcast.check(
            reread = { repo.ownSend(tx.hash) }, open = TxMoves.IN_FLIGHT,
            verify = { BroadcastGuard.check(reads.net, account, it) },
            reject = { repo.updateStatus(it.hash, TxStatus.REJECTED, clock.nowMs(), error = BroadcastGuard.MISMATCH_ERROR, onlyFrom = TxMoves.MISMATCH_FROM) },
        ) as? Rebroadcast.Check.Ready ?: return null
        val row = ready.row
        val raw = row.raw!!
        val checked = ready.tx
        val hash = Hex.encode(FlickCore.keccak256(raw))
        val answers = lane.broadcastAnswers(checked) ?: return DropRules.Resend.NO_ANSWER
        val r = DropRules.resend(hash, answers)
        val open = TxMoves.UNSENT
        if (r == DropRules.Resend.ACCEPTED) {
            repo.updateStatus(row.hash, TxStatus.PENDING, clock.nowMs(), onlyFrom = open)
        } else if (row.status == TxStatus.SIGNED && r != DropRules.Resend.KNOWN) {
            repo.updateStatus(row.hash, TxStatus.UNSEEN, clock.nowMs(), onlyFrom = open)
        }
        return r
    }

    private val settleSeen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    suspend fun revive(dead: List<TxRow>, results: List<RpcResult>, chainNonce: Long?, inFlight: List<TxRow>, notRead: List<Long> = emptyList()) {
        val open = ArrayList<Long>(notRead)
        if (dead.size >= WalletRepository.DEAD_WATCH_MAX) dead.last().nonce?.let { open += it }
        val finalNonce = DropRules.nonce(results[dead.size])
        dead.forEachIndexed { i, row ->
            val nonce = row.nonce ?: return@forEachIndexed
            when (DropRules.revive(row.status, nonce, results[i], chainNonce, inFlight.any { (it.nonce ?: -1) > nonce })) {
                DropRules.Revive.APPLY_RECEIPT -> {
                    val value = (results[i] as RpcResult.Ok).value
                    EthParse.receipt(value)?.let { applyMined(row, value, it, TxMoves.DEAD_RECEIPT_FROM) }
                    settleSeen.remove(row.hash)
                }
                DropRules.Revive.UNDROP -> {
                    repo.updateStatus(row.hash, TxStatus.PENDING, clock.nowMs(), onlyFrom = TxMoves.UNDROP_FROM, clearStreak = true)
                    dropChecked.remove(row.hash)
                    resend(row)
                    open += nonce
                }
                DropRules.Revive.OPEN -> open += nonce
                DropRules.Revive.SETTLED_OR_WAIT -> if (finalNonce != null && nonce < finalNonce && !settleSeen.add(row.hash)) {
                    settleSeen.remove(row.hash)
                } else {
                    open += nonce
                }
            }
        }
        DropRules.deadHorizon(finalNonce, open)?.let { repo.raiseDeadHorizon(it, reads.net.native.chain) }
    }
}
