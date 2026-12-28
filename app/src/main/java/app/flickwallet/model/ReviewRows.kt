package app.flickwallet.model

import java.math.BigInteger
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.AssetId
import app.flickwallet.ui.spokenAmount

import app.flickwallet.data.format.AmountUsd
object ReviewRows {
    val ESTIMATED_FEE: String get() = AppText(app.flickwallet.R.string.fee_estimated)
    val MAX_FEE: String get() = AppText(app.flickwallet.R.string.fee_max)

    data class Row(val label: String, val value: String, val spokenValue: String, val usd: String? = null)

    data class Change(val asset: AssetId, val balance: BigInteger?, val amount: BigInteger, val fee: BigInteger)

    fun leftAfter(
        sent: AssetId, sentBalance: BigInteger?, amount: BigInteger, feeAsset: AssetId, feeBalance: BigInteger?, fee: BigInteger,
        usd: (units: BigInteger, asset: AssetId) -> java.math.BigDecimal? = { _, _ -> null },
    ): List<Row> {
        val changes = if (sent == feeAsset) listOf(Change(sent, sentBalance, amount, fee))
        else listOf(Change(sent, sentBalance, amount, BigInteger.ZERO), Change(feeAsset, feeBalance, BigInteger.ZERO, fee))
        return changes.map { row(it, usd) }
    }

    fun label(a: AssetId): String = AppText(app.flickwallet.R.string.review_left, a.symbol)

    private fun row(c: Change, usd: (BigInteger, AssetId) -> java.math.BigDecimal?): Row {
        val left = c.balance?.let { (it - c.amount - c.fee).max(BigInteger.ZERO) }
        val value = left?.let { Money.amountWithUnit(it, c.asset) } ?: AmountUsd.DASH
        return Row(label(c.asset), value, if (left == null) AppText(app.flickwallet.R.string.review_left_unknown_spoken) else spokenAmount(value), left?.let { usd(it, c.asset) }?.let(Money::usd))
    }
}
