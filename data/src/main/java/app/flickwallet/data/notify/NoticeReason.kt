package app.flickwallet.data.notify

import app.flickwallet.data.store.TxStatus

enum class NoticeReason {
    POST,
    HIDDEN_ACCOUNT,
    NOTIFICATIONS_OFF_OR_NOT_ALLOWED,
    OUTGOING_NOT_POSTED,
    LIKELY_SPAM,
    UNDER_ONE_CENT,
    ZERO_AMOUNT,
    SAME_PAYMENT_ALREADY_TOLD,
    NOT_ON_THE_NETWORK_YET,
    NOT_LIVE,
    STAGED_ABOVE_A_GAP,
    ALREADY_TOLD,
    BEFORE_BASELINE,
    ;

    val text: String get() = name.lowercase().replace('_', ' ')

    companion object {
        fun of(hidden: Boolean, silent: Boolean, outgoingNotPosted: Boolean, spam: Boolean, zero: Boolean, samePayment: Boolean, underCent: Boolean = false): NoticeReason = when {
            hidden -> HIDDEN_ACCOUNT
            silent -> NOTIFICATIONS_OFF_OR_NOT_ALLOWED
            outgoingNotPosted -> OUTGOING_NOT_POSTED
            spam -> LIKELY_SPAM
            underCent -> UNDER_ONE_CENT
            zero -> ZERO_AMOUNT
            samePayment -> SAME_PAYMENT_ALREADY_TOLD
            else -> POST
        }

        fun waiting(status: TxStatus?, staged: Boolean, told: Boolean): NoticeReason = when {
            told -> ALREADY_TOLD
            status == TxStatus.SIGNED || status == TxStatus.UNSEEN -> NOT_ON_THE_NETWORK_YET
            status != TxStatus.PENDING && status != TxStatus.CONFIRMED && status != TxStatus.FINAL -> NOT_LIVE
            staged -> STAGED_ABOVE_A_GAP
            else -> BEFORE_BASELINE
        }
    }
}
