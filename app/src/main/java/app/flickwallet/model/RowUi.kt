package app.flickwallet.model

import app.flickwallet.R
import androidx.compose.runtime.Immutable
import app.flickwallet.data.format.AmountUsd
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.format.Money
import app.flickwallet.data.format.Unsent
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.ui.AddressForm
import app.flickwallet.ui.Dir
import app.flickwallet.ui.shortAddress

import app.flickwallet.core.ChainKind
import app.flickwallet.data.btc.BtcLedger
import app.flickwallet.data.format.VisibleRows
import app.flickwallet.data.model.AssetId
@Immutable
data class RowUi(
    val id: Long,
    val symbol: String,
    val dir: Dir,
    val verb: String,
    val who: String,
    val time: String,
    val status: String?,
    val tone: Tone,
    val amount: String,
    val received: Boolean,
    val struck: Boolean,
    val group: String,
    val ownName: String? = null,
    val usd: String? = null,
    val asset: AssetId? = null,
    val counterparty: String? = null,
    val hash: String = "",
    val atMs: Long? = null,
    val spam: Boolean = false,
    val groupMs: Long? = null,
    val whoSaid: String = who,
    val address: String? = null,
    val searchAmount: String = amount,
) {
    enum class Tone { NORMAL, WARN, DANGER }

    fun whoIn(form: AddressForm): String = address?.let(form::of) ?: who

    companion object {
        fun finalMinutes(block: Long, head: Long): Long? {
            val blocks = block + 96 - head
            return if (blocks <= 0) null else (blocks * 12 + 59) / 60
        }

        const val PENDING = "Pending"

        fun groupLabel(group: String): String = when (group) {
            PENDING -> AppText(R.string.activity_pending)
            HomeFormat.TODAY -> AppText(R.string.day_today)
            HomeFormat.YESTERDAY -> AppText(R.string.day_yesterday)
            else -> group
        }

        fun of(
            t: TxRow, head: Long?, now: Long, info: VisibleRows.Info? = null,
            unsent: Unsent.State? = Unsent.of(t, listOf(t)),
            nameOf: (String) -> String? = { null },
            usd: AmountUsd.Inputs = AmountUsd.NONE,
        ): RowUi {
            val out = t.direction == Direction.OUT
            val own = t.counterparty?.let(nameOf)
            val who = if (own != null) "" else t.counterparty?.let(::shortAddress)
            val address = t.counterparty.takeIf { own == null }
            val to = who?.let { AppText(R.string.row_to, it) } ?: ""
            val value = Money.listWithUnit(t.amount, t.asset)
            val movedNothing = unsent != null || t.status == TxStatus.REJECTED
            val amount = if (Money.isLess(t.amount, t.asset) || (out && movedNothing)) value else (if (out) "−" else "+") + value
            val known = t.shownAt(info?.earliestMs)
            val inFlight = out && (t.status == TxStatus.SIGNED || t.status == TxStatus.PENDING || t.status == TxStatus.UNSEEN)
            val group = if (inFlight) PENDING else t.knownAt?.let { HomeFormat.group(it, now) } ?: PENDING
            val p = RowParts(t, own, amount, usd, known, group, if (group == PENDING) null else t.knownAt, who.orEmpty(), address)
            val since = p.since
            fun r(verb: String, whoLine: String, status: String? = null, tone: Tone = Tone.NORMAL, struck: Boolean = false, dir: Dir = Dir.OUT, time: String = p.clock) =
                p.row(verb, whoLine, status, tone, struck, dir, time)
            return when {
                !out && who != null -> r(OutWords.RECEIVED, AppText(R.string.row_from, who), dir = Dir.IN)
                !out -> r(OutWords.RECEIVED, AppText(R.string.row_sender_unknown), dir = Dir.IN)
                t.status == TxStatus.SIGNED || t.status == TxStatus.PENDING ->
                    r(AppText(R.string.row_sending), to, if (info?.stuck == true) SpeedUpText.STUCK_ROW else null, tone = Tone.WARN, dir = Dir.PENDING, time = since)
                t.status == TxStatus.UNSEEN -> r(AppText(R.string.row_sending), to, AppText(R.string.row_retrying), Tone.WARN, dir = Dir.PENDING, time = since)
                t.status == TxStatus.REJECTED -> r(AppText(R.string.row_not_sent), to, AppText(R.string.row_rejected), struck = true, dir = Dir.FAILED)
                t.status == TxStatus.FAILED -> r(AppText(R.string.row_failed), to, AppText(if (t.error == "reverted") R.string.row_reverted_fee else R.string.row_out_of_gas_fee), Tone.DANGER, true, Dir.FAILED)
                unsent != null -> UnsentText.of(t, unsent).let { u -> r(u.rowVerb, to, u.rowStatus, struck = true, dir = u.dir) }
                t.status == TxStatus.CONFIRMED && head != null && t.block != null ->
                    r(OutWords.verb(t), to, TransactionStatusText.confirmed(t, head, now).row)
                else -> r(OutWords.verb(t), to)
            }
        }

        fun ofBtc(t: TxRow, tip: Long?, now: Long, nameOf: (String) -> String? = { null }, usd: AmountUsd.Inputs = AmountUsd.NONE): RowUi {
            val out = t.direction == Direction.OUT
            val many = t.counterparty?.takeIf { it.startsWith(BtcLedger.MANY_INPUTS) }
                ?.removePrefix(BtcLedger.MANY_INPUTS)?.toIntOrNull()
            val own = if (many == null && t.counterparty != BtcLedger.DATA_OUTPUT) t.counterparty?.let(nameOf) else null
            val who = when {
                own != null -> ""
                many != null -> AppText(R.string.row_many_addresses, many)
                t.counterparty == BtcLedger.DATA_OUTPUT -> AppText(R.string.row_data_output)
                else -> t.counterparty?.let(::shortAddress)
            }
            val value = Money.listWithUnit(t.amount, t.asset)
            val rejected = t.status == TxStatus.REJECTED
            val amount = if (out && rejected) value else (if (out) "−" else "+") + value
            val pending = t.status == TxStatus.SIGNED || t.status == TxStatus.PENDING || t.status == TxStatus.UNSEEN
            val address = t.counterparty.takeIf { own == null && many == null && it != BtcLedger.DATA_OUTPUT }
            val p = RowParts.of(t, own, amount, usd, pending, now, who.orEmpty(), address)
            val since = p.since
            fun r(verb: String, whoLine: String, status: String? = null, tone: Tone = Tone.NORMAL, struck: Boolean = false, dir: Dir = Dir.OUT, time: String = p.clock) =
                p.row(verb, whoLine, status, tone, struck, dir, time)
            val confirmedLine = if (t.status == TxStatus.CONFIRMED || t.status == TxStatus.FINAL) BtcConfs.line(t.block, tip) else null
            val unconfirmed = AppText(R.string.activity_pending)
            return when {
                !out && pending -> r(AppText(R.string.row_receiving), AppText(R.string.row_from, who ?: "").trimEnd(), unconfirmed, tone = Tone.WARN, dir = Dir.PENDING, time = since)
                !out -> r(OutWords.RECEIVED, AppText(R.string.row_from, who ?: "").trimEnd(), confirmedLine, dir = Dir.IN)
                t.status == TxStatus.UNSEEN -> r(AppText(R.string.row_sending), AppText(R.string.row_to, who ?: ""), AppText(R.string.row_retrying), Tone.WARN, dir = Dir.PENDING, time = since)
                pending -> r(AppText(R.string.row_sending), AppText(R.string.row_to, who ?: ""), unconfirmed, tone = Tone.WARN, dir = Dir.PENDING, time = since)
                rejected -> r(AppText(R.string.row_not_sent), AppText(R.string.row_to, who ?: ""), AppText(R.string.row_rejected), struck = true, dir = Dir.FAILED)
                else -> r(OutWords.verb(t), AppText(R.string.row_to, who ?: ""), confirmedLine)
            }
        }

        fun ofTron(t: TxRow, now: Long, nameOf: (String) -> String? = { null }, usd: AmountUsd.Inputs = AmountUsd.NONE): RowUi {
            val out = t.direction == Direction.OUT
            val own = t.counterparty?.let(nameOf)
            val who = if (own != null) "" else t.counterparty?.let(::shortAddress) ?: ""
            val address = t.counterparty.takeIf { own == null }
            val value = Money.listWithUnit(t.amount, t.asset)
            val ended = t.status == TxStatus.REJECTED || t.status == TxStatus.EXPIRED
            val amount = if (Money.isLess(t.amount, t.asset) || (out && ended)) value else (if (out) "−" else "+") + value
            val pending = t.status.inFlight
            val p = RowParts.of(t, own, amount, usd, pending, now, who, address)
            val since = p.since
            fun r(verb: String, whoLine: String, status: String? = null, tone: Tone = Tone.NORMAL, struck: Boolean = false, dir: Dir = Dir.OUT, time: String = p.clock) =
                p.row(verb, whoLine, status, tone, struck, dir, time)
            return when {
                !out -> r(OutWords.RECEIVED, AppText(R.string.row_from, who).trimEnd(), dir = Dir.IN)
                t.status == TxStatus.UNSEEN -> r(AppText(R.string.row_sending), AppText(R.string.row_to, who), AppText(R.string.row_retrying), Tone.WARN, dir = Dir.PENDING, time = since)
                pending -> r(AppText(R.string.row_sending), AppText(R.string.row_to, who), tone = Tone.WARN, dir = Dir.PENDING, time = since)
                t.status == TxStatus.REJECTED -> r(AppText(R.string.row_not_sent), AppText(R.string.row_to, who), AppText(R.string.row_rejected), struck = true, dir = Dir.FAILED)
                t.status == TxStatus.EXPIRED -> r(AppText(R.string.row_not_sent), AppText(R.string.row_to, who), AppText(R.string.row_expired), struck = true, dir = Dir.ENDED)
                t.status == TxStatus.FAILED -> r(AppText(R.string.row_failed), AppText(R.string.row_to, who), AppText(R.string.row_fee_charged), Tone.DANGER, true, Dir.FAILED)
                t.status == TxStatus.CONFIRMED -> r(OutWords.verb(t), AppText(R.string.row_to, who),
                    if (t.asset.chain == ChainKind.SOLANA) null else AppText(R.string.row_final_in, 1))
                else -> r(OutWords.verb(t), AppText(R.string.row_to, who))
            }
        }

        fun ordered(rows: List<RowUi>): List<RowUi> =
            rows.filter { it.group == PENDING } + rows.filter { it.group != PENDING }
    }
}

private class RowParts(
    val t: TxRow,
    val own: String?,
    val amount: String,
    usd: AmountUsd.Inputs,
    val known: Long?,
    val group: String,
    val groupMs: Long?,
    val shown: String,
    val address: String?,
) {
    val symbol = HomeFormat.coin(t.asset)
    val dollars = usd.of(t.amount, t.asset)
    val clock = known?.let { HomeFormat.clock(it) } ?: ""
    val since = if (known == null) "" else AppText(R.string.row_since, clock)

    fun row(verb: String, whoLine: String, status: String?, tone: RowUi.Tone, struck: Boolean, dir: Dir, time: String) =
        RowUi(
            t.id, symbol, dir, verb, shown, time, status, tone, amount, t.direction != Direction.OUT, struck, group, own, dollars, t.asset, t.counterparty, t.hash, known,
            groupMs = groupMs, whoSaid = if (own != null) whoLine.trimEnd() else whoLine, address = address,
            searchAmount = if (t.asset == AssetId.BTC) Money.exact(t.amount, t.asset) else amount,
        )

    companion object {
        fun of(t: TxRow, own: String?, amount: String, usd: AmountUsd.Inputs, pending: Boolean, now: Long, shown: String, address: String?): RowParts {
            val known = t.knownAt
            val group = if (pending) RowUi.PENDING else known?.let { HomeFormat.group(it, now) } ?: RowUi.PENDING
            return RowParts(t, own, amount, usd, known, group, known.takeIf { group != RowUi.PENDING }, shown, address)
        }
    }
}

object TransactionStatusText {
    val FINAL: String get() = AppText(R.string.status_final)

    val CONFIRMED: String get() = AppText(R.string.status_confirmed)

    data class Confirmed(val row: String?, val detail: String, val confirmations: Long?)

    fun confirmed(t: TxRow, head: Long?, now: Long): Confirmed {
        val block = t.block
        val minutes = if (block != null && head != null) RowUi.finalMinutes(block, head) else null
        val row = minutes?.let { AppText(R.string.row_final_in, it) }
        val detail = CONFIRMED
        val confirmations = if (block != null && head != null && head >= block) head - block + 1 else null
        return Confirmed(row, detail, confirmations)
    }
}
