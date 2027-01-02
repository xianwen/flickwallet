package app.flickwallet.fee

import app.flickwallet.model.AppText
import app.flickwallet.R
import app.flickwallet.model.UsdText
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import app.flickwallet.core.ChainKind
import app.flickwallet.data.format.AmountUsd
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.price.PricePair
import app.flickwallet.model.spokenAmount

import app.flickwallet.model.FeeTiers
enum class FeeAsset(val asset: AssetId, val pair: PricePair) {
    BTC(AssetId.BTC, PricePair.BTC_USD),
    BNB(AssetId.BNB, PricePair.BNB_USD),
    ETH(AssetId.ETH, PricePair.ETH_USD),
    TRX(AssetId.TRX, PricePair.TRX_USD),
    SOL(AssetId.SOL, PricePair.SOL_USD),
    ;

    fun native(units: BigInteger): String = when (this) {
        BTC -> Money.feeBtc(units)
        BNB -> Money.exact(units, AssetId.BNB) + " BNB"
        ETH -> FeeTiers.eth6(units).removeSuffix("\u00A0ETH") + " ETH"
        TRX -> Money.amount(units, AssetId.TRX) + " " + AssetId.TRX.symbol
        SOL -> Money.solCost(units)
    }

    companion object {
        fun of(asset: AssetId): FeeAsset = when (asset.chain) {
            ChainKind.BTC -> BTC
            ChainKind.ETH -> ETH
            ChainKind.BNB -> BNB
            ChainKind.TRON -> TRX
            ChainKind.SOLANA -> SOL
        }
    }
}

fun interface FeePrices {
    fun answer(fee: FeeAsset): BigInteger?

    companion object {
        val NONE = FeePrices { null }
    }
}

fun AmountUsd.Inputs.feePrices(): FeePrices = FeePrices { prices.answer(it.pair) }

enum class FeeCents {
    HALF_UP,
}

data class FeeDisplay(
    val native: String,
    val dollars: String?,
    val nativeSpoken: String,
    val dollarsSpoken: String?,
) {
    val usd: String? get() = dollars?.let { "($it)" }

    val text: String get() = usd?.let { "$native $it" } ?: native
}

object FeeModel {
    fun display(units: BigInteger, fee: FeeAsset, prices: FeePrices, showUsd: Boolean, cents: FeeCents = FeeCents.HALF_UP): FeeDisplay {
        val native = fee.native(units)
        val value = usdValue(units, fee, prices, showUsd)
        val shown = value?.setScale(2, when (cents) { FeeCents.HALF_UP -> RoundingMode.HALF_UP })
        val (dollars, said) = when {
            !showUsd || units.signum() <= 0 -> null to null
            value == null || shown == null -> null to null
            shown.signum() == 0 -> UsdText.usd(value) to AppText(R.string.fee_less_than_cent_spoken)
            else -> UsdText.usd(shown) to dollarsSpoken(shown)
        }
        return FeeDisplay(native, dollars, spokenAmount(native), said)
    }

    fun usdValue(units: BigInteger, fee: FeeAsset, prices: FeePrices, showUsd: Boolean): BigDecimal? {
        if (!showUsd || units.signum() <= 0) return null
        val answer = prices.answer(fee)?.takeIf { it.signum() > 0 } ?: return null
        return BigDecimal(units * answer, fee.asset.decimals + 8)
    }

    fun dollarsSpoken(v: BigDecimal): String {
        val c = v.setScale(2, RoundingMode.DOWN).movePointRight(2).toBigInteger().toLong()
        val d = c / 100
        val r = c % 100
        fun cents(n: Long) = if (n == 1L) AppText(R.string.fee_spoken_cent_one) else AppText(R.string.fee_spoken_cents, n)
        if (d == 0L) return cents(r)
        val dollars = if (d == 1L) AppText(R.string.fee_spoken_dollar_one) else AppText(R.string.fee_spoken_dollars, d)
        return when {
            r == 0L -> dollars
            r < 10 -> AppText(R.string.fee_spoken_dollars_cents, dollars, cents(r))
            else -> AppText(R.string.fee_spoken_dollars_short, dollars, r)
        }
    }
}
