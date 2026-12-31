package app.flickwallet.model

import app.flickwallet.R
import app.flickwallet.data.format.BtcAmount
import app.flickwallet.data.model.AssetId
import java.math.BigInteger

object BtcSats {
    fun line(amount: BigInteger, asset: AssetId): String? {
        if (asset != AssetId.BTC) return null
        val count = BtcAmount.detailSats(amount) ?: return null
        return if (amount.abs() == BigInteger.ONE) AppText(R.string.detail_sat_one) else AppText(R.string.detail_sats, count)
    }
}
