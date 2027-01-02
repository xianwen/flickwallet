package app.flickwallet.data.price

import java.math.BigInteger
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.PriceRow

val AssetId.pricePair: PricePair
    get() = when (this) {
        AssetId.BTC -> PricePair.BTC_USD
        AssetId.ETH -> PricePair.ETH_USD
        AssetId.TRX -> PricePair.TRX_USD
        AssetId.SOL -> PricePair.SOL_USD
        AssetId.BNB -> PricePair.BNB_USD
        AssetId.BINANCE_PEG_USDC, AssetId.USDC_SOL, AssetId.USDC_ETH -> PricePair.USDC_USD
        AssetId.BINANCE_PEG_USDT, AssetId.USDT_SOL, AssetId.USDT_ETH, AssetId.USDT_TRON -> PricePair.USDT_USD
    }

val PricePair.stable: Boolean
    get() = when (this) {
        PricePair.BTC_USD, PricePair.ETH_USD, PricePair.TRX_USD, PricePair.SOL_USD, PricePair.BNB_USD -> false
        PricePair.USDC_USD, PricePair.USDT_USD -> true
    }

val AssetId.stable: Boolean get() = pricePair.stable

data class UsdPrices(val answers: Map<PricePair, BigInteger> = emptyMap()) {
    fun answer(asset: AssetId): BigInteger? = answer(asset.pricePair)

    fun answer(pair: PricePair): BigInteger? = answers[pair] ?: StablePrice.ONE.takeIf { pair.stable }

    fun with(pair: PricePair, answer: BigInteger?): UsdPrices = if (answer == null) this else UsdPrices(answers + (pair to answer))

    fun stableOnly(): UsdPrices = UsdPrices(answers.filterKeys { it.stable })

    companion object {
        val NONE = UsdPrices()

        fun forSend(saved: UsdPrices?, asset: AssetId, pair: PricePair, answer: BigInteger?): UsdPrices? =
            if (saved == null && asset.stable) null else (saved?.stableOnly() ?: NONE).with(pair, answer)

        fun of(rows: Map<PricePair, PriceRow?>, nowMs: Long): UsdPrices = UsdPrices(
            PricePair.entries.mapNotNull { p ->
                val answer = if (p.stable) StablePrice.shown(rows[p]) else HomeFormat.usableAnswer(rows[p], nowMs)
                answer?.let { p to it }
            }.toMap(),
        )
    }
}

object StablePrice {
    val ONE: BigInteger = BigInteger.TEN.pow(PriceFeed.DECIMALS)

    val LOW: BigInteger = BigInteger.valueOf(99_500_000)
    val HIGH: BigInteger = BigInteger.valueOf(100_500_000)

    val pairs: Set<PricePair> = PricePair.entries.filter { it.stable }.toSet()

    fun band(answer: BigInteger): BigInteger = if (answer >= LOW && answer <= HIGH) ONE else answer

    fun shown(row: PriceRow?): BigInteger =
        row?.takeIf { it.answer.signum() > 0 }?.let { r ->
            val a = if (r.decimals == PriceFeed.DECIMALS) r.answer else java.math.BigDecimal(r.answer, r.decimals).movePointRight(PriceFeed.DECIMALS).toBigInteger()
            a.takeIf { it.signum() > 0 }?.let(::band)
        } ?: ONE
}
