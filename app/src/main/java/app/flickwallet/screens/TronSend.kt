package app.flickwallet.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import app.flickwallet.core.Network
import app.flickwallet.data.chain.tron.TronSendPlan
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.AssetId
import app.flickwallet.model.SendText

import app.flickwallet.core.ChainKind
import app.flickwallet.model.DetailRows
import app.flickwallet.model.FeeText
import app.flickwallet.model.AppText
import app.flickwallet.model.UsdText
import app.flickwallet.R
object TronFeeText {
    fun trx(sun: Long): String = Money.amount(sun.toBigInteger(), AssetId.TRX) + " " + AssetId.TRX.symbol

    data class Usd(val text: String, val spoken: String?, val dollars: String? = null)

    fun usd(sun: Long, trxUsdAnswer: java.math.BigInteger?, showUsd: Boolean): Usd? {
        if (!showUsd || sun <= 0) return null
        val v = trxUsdAnswer?.let { Money.usdValue(sun.toBigInteger(), AssetId.TRX, it) }
            ?: return null
        val cents = v.setScale(2, java.math.RoundingMode.HALF_UP)
        if (cents.signum() == 0) {
            val under = "<\u00A0" + UsdText.symbol + "0.01"
            return Usd("($under)", AppText(R.string.fee_less_than_cent_spoken), under)
        }
        val d = SendText.feeUsd(v)
        return Usd("($d)", FeeText.dollars(cents), d)
    }

    fun fee(p: TronSendPlan): String = trx(p.fee.toLong())

    fun burn(sun: Long): String = if (sun == 0L) AppText(R.string.tron_fee_free) else Money.amountWithUnit(sun.toBigInteger(), AssetId.TRX)

    fun keeps(p: TronSendPlan, usd: Usd? = null): String? = p.worstSun.takeIf { it > 0 }?.let {
        AppText(R.string.tron_fee_up_to, Money.amountWithUnit(it.toBigInteger(), AssetId.TRX)) + usd?.let { u -> " ${u.text}" }.orEmpty()
    }

    fun newAccount(p: TronSendPlan, usd: Usd? = null): String? = p.activationSun.takeIf { it > 0 && !p.recipientActivated }?.let {
        AppText(R.string.tron_new_account)
    }

    fun network(n: Network) = DetailRows.network(ChainKind.TRON, n)
}
