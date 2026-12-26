package app.flickwallet.data.format

import app.flickwallet.data.send.Stuck
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus

object VisibleRows {
    private fun own(r: TxRow) = r.logIndex == -1L && r.direction == Direction.OUT && r.nonce != null

    private fun rank(r: TxRow): Int = when (r.status) {
        TxStatus.CONFIRMED, TxStatus.FINAL, TxStatus.FAILED -> 0
        TxStatus.SIGNED, TxStatus.PENDING, TxStatus.UNSEEN -> 1
        TxStatus.REJECTED -> 3
        else -> 2
    }

    private val best = compareBy<TxRow>({ rank(it) }, { -it.createdAt }, { -it.id })

    private fun key(r: TxRow) = Triple(r.nonce!!, r.asset, r.counterparty?.lowercase() to r.amount)

    fun groups(rows: List<TxRow>): List<List<TxRow>> = rows.filter(::own).groupBy(::key).values.toList()

    fun isRejectedSpeedUp(row: TxRow, rows: List<TxRow>): Boolean =
        row.status == TxStatus.REJECTED && own(row) && rows.any { it !== row && it.id != row.id && own(it) && it.status != TxStatus.REJECTED && key(it) == key(row) }

    fun samePayment(a: TxRow, b: TxRow): Boolean = own(a) && own(b) && key(a) == key(b)

    fun representative(row: TxRow, rows: List<TxRow>): TxRow {
        if (!own(row)) return row
        val group = rows.filter { own(it) && key(it) == key(row) }
        return if (group.size > 1) group.minWith(best) else row
    }

    fun of(rows: List<TxRow>): List<TxRow> {
        val hidden = hidden(rows)
        return if (hidden.isEmpty()) rows else rows.filter { it.id !in hidden }
    }

    fun hidden(rows: List<TxRow>): Set<Long> =
        groups(rows).filter { it.size > 1 }.flatMap { group -> val keep = group.minWith(best); group.filter { it !== keep }.map { it.id } }.toSet()

    fun window(window: List<TxRow>, siblings: List<TxRow>, limit: Int): List<TxRow> {
        val ids = window.mapTo(HashSet()) { it.id }
        val hidden = hidden(window + siblings.filter { it.id !in ids })
        return window.filter { it.id !in hidden }.take(limit)
    }

    data class Info(
        val stuck: Boolean = false,
        val behind: Boolean = false,
        val spedUpAtMs: Long? = null,
        val speedUpNotNeeded: Boolean = false,
        val earliestMs: Long? = null,
    )

    fun info(rows: List<TxRow>, checkedMs: Long?): Map<Long, Info> {
        val inFlight = rows.filter { own(it) && it.status.inFlight }
        val out = HashMap<Long, Info>()
        for (group in groups(rows)) {
            val earliest = group.minOf { it.createdAt }
            val original = group.minWith(compareBy({ it.createdAt }, { it.id }))
            val real = group.filter { it.status != TxStatus.REJECTED }
            for (row in group) {
                val lower = inFlight.any { it.nonce!! < row.nonce!! }
                val behind = row.status == TxStatus.PENDING && lower
                out[row.id] = Info(
                    stuck = !lower && Stuck.isStuck(row, checkedMs),
                    behind = behind,
                    spedUpAtMs = if (row !== original && group.size > 1) row.createdAt else null,
                    speedUpNotNeeded = row === original && (row.status == TxStatus.CONFIRMED || row.status == TxStatus.FINAL || row.status == TxStatus.FAILED) && real.size > 1,
                    earliestMs = earliest,
                )
            }
        }
        return out
    }
}
