package app.flickwallet.data.send

import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus

sealed interface SpeedUpQuote {
    data class Ok(val quote: SendQuote) : SpeedUpQuote

    data class Done(val ownReceipt: Boolean) : SpeedUpQuote

    data object OverLimit : SpeedUpQuote

    data object NoEth : SpeedUpQuote

    data object NotPending : SpeedUpQuote

    data class Unavailable(val rateLimitedUntilMs: Long?) : SpeedUpQuote
}

object Stuck {
    const val AFTER_MS = 60_000L

    fun isStuck(row: TxRow, checkedMs: Long?): Boolean =
        row.direction == Direction.OUT && row.logIndex == -1L && row.status == TxStatus.PENDING &&
            checkedMs != null && checkedMs - row.createdAt >= AFTER_MS

    fun canSpeedUp(row: TxRow, receiptFound: Boolean, latestNonce: Long): Boolean =
        row.direction == Direction.OUT && row.logIndex == -1L && row.status == TxStatus.PENDING &&
            row.nonce != null && !receiptFound && latestNonce <= row.nonce
}
