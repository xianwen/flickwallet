package app.flickwallet.data.format

import java.math.BigInteger
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.price.UsdPrices

object AmountUsd {
    const val DASH = AssetDisplay.PENDING

    data class Inputs(
        val showUsd: Boolean,
        val display: Map<AssetId, AssetDisplay>,
        val prices: UsdPrices = UsdPrices.NONE,
        val read: Boolean = true,
        val usdSymbol: String = Money.USD,
    ) {
        fun of(units: BigInteger, asset: AssetId): String? {
            if (!showUsd) return null
            if (display.forAsset(asset).show == AssetDisplay.Show.TOKEN) return null
            if (!read) return DASH
            return Money.usdValue(units.abs(), asset, prices)?.let { Money.usd(it, usdSymbol) } ?: DASH
        }

        fun usdValue(units: BigInteger, asset: AssetId): java.math.BigDecimal? = if (read) Money.usdValue(units, asset, prices) else null
    }

    val NONE = Inputs(false, emptyMap())
}
