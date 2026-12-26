package app.flickwallet.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import java.math.BigInteger
import app.flickwallet.data.format.Money
import app.flickwallet.data.send.FeeMath
import app.flickwallet.model.SendText

object BtcFeeText {
    fun tier(feeSat: BigInteger?, usd: java.math.BigDecimal?): Pair<String, String?> {
        if (feeSat == null) return "Not enough BTC" to null
        val dollars = usd?.takeIf { it.signum() > 0 }?.let { SendText.feeUsd(it) } ?: return Money.feeBtc(feeSat) to null
        return dollars to Money.feeBtc(feeSat)
    }

    fun highFee(pct: Int): String =
        "Fee ${if (pct >= FeeMath.HIGH_FEE_PERCENT_CAP) "over 999%" else "$pct%"} of amount"
}
