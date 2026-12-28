package app.flickwallet.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import java.math.BigInteger
import app.flickwallet.data.format.Money
import app.flickwallet.data.send.FeeMath
import app.flickwallet.model.SendText
import app.flickwallet.model.AppText
import app.flickwallet.R

object BtcFeeText {
    fun tier(feeSat: BigInteger?, usd: java.math.BigDecimal?): Pair<String, String?> {
        if (feeSat == null) return AppText(R.string.send_not_enough, "BTC") to null
        val dollars = usd?.takeIf { it.signum() > 0 }?.let { SendText.feeUsd(it) } ?: return Money.feeBtc(feeSat) to null
        return dollars to Money.feeBtc(feeSat)
    }

    fun highFee(pct: Int): String =
        AppText(R.string.fee_share, if (pct >= FeeMath.HIGH_FEE_PERCENT_CAP) AppText(R.string.fee_share_over) else "$pct%")
}
