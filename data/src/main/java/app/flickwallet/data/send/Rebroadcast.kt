package app.flickwallet.data.send

import app.flickwallet.core.CoreFailure
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus

object TxMoves {
    val IN_FLIGHT: Set<TxStatus> = setOf(TxStatus.SIGNED, TxStatus.PENDING, TxStatus.UNSEEN)

    val UNSENT: Set<TxStatus> = setOf(TxStatus.SIGNED, TxStatus.UNSEEN)

    val ACCEPTED_FROM: Set<TxStatus> = UNSENT

    val NO_ANSWER_FROM: Set<TxStatus> = setOf(TxStatus.SIGNED)

    val MISMATCH_FROM: Set<TxStatus> = setOf(TxStatus.SIGNED)

    val REFUSED_FROM: Set<TxStatus> = IN_FLIGHT

    val REPLACE_FROM: Set<TxStatus> = IN_FLIGHT

    val UNDROP_FROM: Set<TxStatus> = setOf(TxStatus.DROPPED)

    val DEAD_RECEIPT_FROM: Set<TxStatus> = setOf(TxStatus.DROPPED, TxStatus.REPLACED, TxStatus.SUPERSEDED)

    val EXPIRE_FROM: Set<TxStatus> = IN_FLIGHT

    val REJECTED_RECEIPT_FROM: Set<TxStatus> = setOf(TxStatus.REJECTED)
}

object Rebroadcast {
    sealed interface Check {
        data class Ready(val row: TxRow, val tx: CheckedTx) : Check

        data object NotOpen : Check

        data class Mismatch(val row: TxRow, val failure: CoreFailure) : Check
    }

    suspend fun check(
        reread: suspend () -> TxRow?,
        open: Set<TxStatus>,
        verify: suspend (TxRow) -> CheckedTx?,
        reject: suspend (TxRow) -> Unit,
    ): Check {
        val row = reread()?.takeIf { it.status in open && it.raw != null } ?: return Check.NotOpen
        return try {
            verify(row)?.let { Check.Ready(row, it) } ?: Check.NotOpen
        } catch (e: CoreFailure) {
            if (row.status in TxMoves.MISMATCH_FROM) reject(row)
            Check.Mismatch(row, e)
        }
    }
}
