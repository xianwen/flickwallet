package app.flickwallet.data.send

import java.math.BigInteger
import app.flickwallet.core.CoreFailure
import app.flickwallet.core.Signed
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.rpc.BroadcastResult
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.data.store.WalletRepository

class OwnSends<S>(
    private val repo: WalletRepository,
    private val chain: Chain<S>,
    private val now: () -> Long,
) {
    interface Chain<S> {
        val planPrefix: String

        val unplannedRows: Boolean

        val negativeNeeds: Int

        suspend fun verify(row: TxRow, planText: String): CheckedTx

        suspend fun sendFirst(tx: CheckedTx): First<S>?

        suspend fun sendTo(provider: S, tx: CheckedTx): Answer?
    }

    sealed interface Answer {
        data object Taken : Answer

        data class Refused(val final: Boolean, val why: String?) : Answer
    }

    class First<S>(val answer: Answer, val others: () -> List<S>)

    data class Unanswered(val from: Set<TxStatus>, val withError: Boolean)

    suspend fun storeSigned(signed: Signed, asset: AssetId, to: String, amount: BigInteger, fee: BigInteger, planText: String) {
        val t = now()
        repo.insertSignedWithPlan(
            TxRow(
                hash = signed.id, direction = Direction.OUT, asset = asset, counterparty = to, amount = amount,
                status = TxStatus.SIGNED, raw = signed.raw, fee = fee, createdAt = t, updatedAt = t,
            ),
            chain.planPrefix,
            planText,
        )
    }

    suspend fun checked(txid: String, signed: Signed?): CheckedTx? {
        val row = repo.ownSend(txid) ?: return if (signed != null) throw CoreFailure.SignedTxMismatch("row") else null
        if (signed == null && row.status !in TxMoves.IN_FLIGHT) return null
        if (signed != null && (signed.id != row.hash || !signed.raw.contentEquals(row.raw ?: ByteArray(0)))) {
            reject(row)
            throw CoreFailure.SignedTxMismatch("raw")
        }
        val text = repo.meta(chain.planPrefix + row.hash)
        if (text == null && chain.unplannedRows) throw CoreFailure.SignedTxMismatch("plan")
        return try {
            chain.verify(row, text ?: throw CoreFailure.SignedTxMismatch("plan"))
        } catch (e: CoreFailure) {
            reject(row)
            throw e
        }
    }

    suspend fun recheck(row: TxRow): Rebroadcast.Check = Rebroadcast.check(
        reread = { repo.ownSend(row.hash) }, open = TxMoves.IN_FLIGHT,
        verify = { r -> repo.meta(chain.planPrefix + r.hash)?.let { chain.verify(r, it) } },
        reject = { reject(it) },
    )

    suspend fun broadcast(tx: CheckedTx, unanswered: Unanswered?): BroadcastResult {
        val first = chain.sendFirst(tx) ?: return noAnswer(tx, unanswered, null)
        val refused = when (val a = first.answer) {
            Answer.Taken -> return accepted(tx)
            is Answer.Refused -> a
        }
        if (!refused.final) return noAnswer(tx, unanswered, refused.why)
        val c = corroborate<S, Answer>(chain.negativeNeeds, refused, first.others(), { chain.sendTo(it, tx) }, { it is Answer.Refused && it.final })
        return when (c) {
            is Corroboration.Agreed -> {
                repo.setOwnStatus(tx.hash, TxStatus.REJECTED, refused.why, now(), onlyFrom = TxMoves.REFUSED_FROM)
                BroadcastResult.Rejected(0, refused.why ?: "refused")
            }
            is Corroboration.Contradicted -> if (c.answer == Answer.Taken) accepted(tx) else noAnswer(tx, unanswered, refused.why)
            Corroboration.Short -> noAnswer(tx, unanswered, refused.why)
        }
    }

    private suspend fun accepted(tx: CheckedTx): BroadcastResult {
        repo.setOwnStatus(tx.hash, TxStatus.PENDING, null, now(), onlyFrom = TxMoves.ACCEPTED_FROM)
        return BroadcastResult.Accepted(tx.hash)
    }

    private suspend fun noAnswer(tx: CheckedTx, unanswered: Unanswered?, why: String?): BroadcastResult {
        if (unanswered != null) repo.setOwnStatus(tx.hash, TxStatus.UNSEEN, why.takeIf { unanswered.withError }, now(), onlyFrom = unanswered.from)
        return BroadcastResult.NoAnswer
    }

    private suspend fun reject(row: TxRow) {
        repo.setOwnStatus(row.hash, TxStatus.REJECTED, BroadcastGuard.MISMATCH_ERROR, now(), onlyFrom = TxMoves.MISMATCH_FROM)
    }
}
