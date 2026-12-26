package app.flickwallet.model

import app.flickwallet.data.store.TxRow

object OutWords {
    const val SENT = "Sent"

    @Suppress("UNUSED_PARAMETER")
    fun verb(t: TxRow): String = SENT

    fun title(t: TxRow): String = verb(t)

    const val RECEIVED = "Received"
}
