package app.flickwallet.data.format

import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus

object Unsent {
    enum class Kind {
        DROPPED,
        DROPPED_EARLIER_WAITING,
        REPLACED_OTHER,
        OWN_SAME_PAYMENT,
        OWN_DIFFERENT_PAYMENT,
        OWN_FAILED,
        SUPERSEDED,
    }

    data class State(
        val kind: Kind,
        val link: TxRow?,
        val stepAtMs: Long,
        val samePayment: Boolean,
    )

    private fun own(r: TxRow) = r.logIndex == -1L && r.direction == Direction.OUT

    private fun mined(r: TxRow) = r.status == TxStatus.CONFIRMED || r.status == TxStatus.FINAL || r.status == TxStatus.FAILED

    fun of(row: TxRow, rows: List<TxRow>): State? {
        if (!own(row)) return null
        val siblings = if (row.nonce == null) emptyList() else rows.filter { own(it) && it.hash != row.hash && it.asset.chain == row.asset.chain && it.nonce == row.nonce }
        fun state(kind: Kind, link: TxRow?, at: Long = row.updatedAt) =
            State(kind, link, at, link != null && VisibleRows.samePayment(row, link))
        return when (row.status) {
            TxStatus.DROPPED -> {
                val waiting = siblings.filter { it.status.inFlight }.maxByOrNull { it.createdAt }
                if (waiting != null) state(Kind.DROPPED_EARLIER_WAITING, waiting) else state(Kind.DROPPED, null)
            }
            TxStatus.REPLACED -> {
                val winner = siblings.filter(::mined).maxByOrNull { it.createdAt }
                when {
                    row.error != TxRow.OWN_PAIR || winner == null -> state(Kind.REPLACED_OTHER, null)
                    winner.status == TxStatus.FAILED -> state(Kind.OWN_FAILED, winner, winner.blockTime ?: winner.updatedAt)
                    VisibleRows.samePayment(row, winner) -> state(Kind.OWN_SAME_PAYMENT, winner, winner.blockTime ?: winner.updatedAt)
                    else -> state(Kind.OWN_DIFFERENT_PAYMENT, winner, winner.blockTime ?: winner.updatedAt)
                }
            }
            TxStatus.SUPERSEDED -> {
                val newer = rows.firstOrNull { own(it) && it.hash == row.replacedBy }
                state(Kind.SUPERSEDED, newer?.let { VisibleRows.representative(it, rows) })
            }
            else -> null
        }
    }
}
