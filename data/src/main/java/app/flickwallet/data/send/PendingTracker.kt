package app.flickwallet.data.send

import app.flickwallet.data.store.TxRow

sealed interface TxVerdict {
    data class Included(
        val height: Long,
        val ok: Boolean,
        val fee: java.math.BigInteger? = null,
        val error: String? = null,
        val final: Boolean = false,
        val timeMs: Long? = null,
    ) : TxVerdict

    data object Known : TxVerdict

    data object Unknown : TxVerdict

    open class Expired(val finalHeight: Long, val finalTimeMs: Long? = null) : TxVerdict
}

interface PendingProbe {
    suspend fun watched(): List<TxRow>

    suspend fun check(rows: List<TxRow>): Map<String, TxVerdict>
}

class PendingTracker(private val probe: PendingProbe, private val chain: Chain) {
    interface Chain {
        suspend fun included(row: TxRow, verdict: TxVerdict) {}

        suspend fun expired(row: TxRow, verdict: TxVerdict.Expired) {}

        fun skip(row: TxRow): Boolean = false

        suspend fun recheck(row: TxRow): Rebroadcast.Check

        suspend fun resend(check: Rebroadcast.Check.Ready)
    }

    suspend fun run() {
        val rows = probe.watched()
        if (rows.isEmpty()) return
        val verdicts = probe.check(rows)
        for (row in rows) {
            when (val v = verdicts[row.hash] ?: continue) {
                TxVerdict.Unknown -> {
                    if (row.status !in TxMoves.IN_FLIGHT || chain.skip(row)) continue
                    val c = chain.recheck(row)
                    if (c is Rebroadcast.Check.Ready) chain.resend(c)
                }
                is TxVerdict.Expired -> if (row.status in TxMoves.EXPIRE_FROM) chain.expired(row, v)
                else -> chain.included(row, v)
            }
        }
    }
}
