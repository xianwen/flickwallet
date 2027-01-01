package app.flickwallet.fee

import app.flickwallet.model.AppText
import app.flickwallet.R
import java.math.BigInteger
import app.flickwallet.core.ChainKind
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.model.SendText
import app.flickwallet.model.UsdText

enum class FeeRowStyle {
    Split,
}

object TxFee {
    data class Shown(val label: String, val units: BigInteger?)

    val NOT_KNOWN: String get() = AppText(R.string.fee_not_known)

    private const val NB = ' '

    private val FIT_LABEL: String get() = SendText.ESTIMATED_FEE
    private val FIT_VALUE_ETH: String get() = "0.000000${NB}ETH (<${NB}${UsdText.symbol}99.99)"

    private val FIT_VALUE_TRX: String get() = "999.99${NB}TRX (${UsdText.symbol}999.99)"

    private val FIT_VALUE_BTC: String get() = "0.00${NB}000${NB}000${NB}BTC (${UsdText.symbol}99.99)"

    fun of(t: TxRow): Shown? {
        if (t.direction != Direction.OUT || t.error == TxRow.NOT_SENDER) return null
        return when (t.status) {
            TxStatus.SIGNED, TxStatus.PENDING -> Shown(SendText.ESTIMATED_FEE, waiting(t) ?: return null)
            TxStatus.CONFIRMED, TxStatus.FINAL, TxStatus.FAILED -> Shown(SendText.FEE_PAID, t.fee)
            else -> null
        }
    }

    private fun waiting(t: TxRow): BigInteger? = when (t.asset.chain) {
        ChainKind.ETH, ChainKind.BNB -> t.pendingFeeEstimate
        ChainKind.SOLANA, ChainKind.TRON, ChainKind.BTC -> t.fee
    }

    fun fit(fee: FeeAsset): Pair<String, String> = when (fee) {
        FeeAsset.BTC -> FIT_LABEL to FIT_VALUE_BTC
        FeeAsset.BNB -> FIT_LABEL to FIT_VALUE_ETH.replace("ETH", "BNB")
        FeeAsset.ETH -> FIT_LABEL to FIT_VALUE_ETH
        FeeAsset.TRX -> FIT_LABEL to FIT_VALUE_TRX
        FeeAsset.SOL -> FIT_LABEL to "0.000006${NB}SOL (${UsdText.symbol}0.01)"
    }

    fun text(t: TxRow, prices: FeePrices, showUsd: Boolean): FeeRowText? {
        val shown = of(t) ?: return null
        val fee = FeeAsset.of(t.asset)
        return FeeRowText.of(shown.label, shown.units?.let { FeeModel.display(it, fee, prices, showUsd) })
    }
}

data class FeeRowText(val label: String, val value: String, val suffix: String?, val stateSpoken: String, val suffixSpoken: String?) {
    companion object {
        fun of(label: String, fee: FeeDisplay?): FeeRowText =
            if (fee == null) FeeRowText(label, TxFee.NOT_KNOWN, null, AppText(R.string.fee_not_known_spoken, label), null)
            else FeeRowText(label, fee.native.replace(' ', ' '), fee.usd, "$label, ${fee.nativeSpoken}", fee.dollarsSpoken)
    }
}
