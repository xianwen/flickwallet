package app.flickwallet.model

import app.flickwallet.data.store.TxRow

object OutWords {
    val SENT: String get() = AppText(app.flickwallet.R.string.row_sent)

    @Suppress("UNUSED_PARAMETER")
    fun verb(t: TxRow): String = SENT

    fun title(t: TxRow): String = verb(t)

    val RECEIVED: String get() = AppText(app.flickwallet.R.string.row_received)
}
