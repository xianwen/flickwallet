package app.flickwallet.data.format

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.price.StablePrice
import app.flickwallet.data.price.UsdPrices
import app.flickwallet.data.price.stable

object Money {
    fun shownDecimals(asset: AssetId): Int = when (asset) {
        AssetId.BTC -> 8
        AssetId.SOL -> 4
        AssetId.BNB, AssetId.ETH -> 4
        AssetId.USDC_ETH, AssetId.USDT_ETH, AssetId.USDT_TRON, AssetId.BINANCE_PEG_USDC, AssetId.BINANCE_PEG_USDT, AssetId.USDC_SOL, AssetId.USDT_SOL, AssetId.TRX -> 2
    }

    fun typedDecimals(asset: AssetId): Int = when (asset) {
        AssetId.ETH -> 8
        AssetId.BNB -> asset.decimals
        AssetId.SOL, AssetId.BTC, AssetId.TRX, AssetId.USDT_ETH, AssetId.USDC_ETH, AssetId.USDT_TRON, AssetId.BINANCE_PEG_USDC, AssetId.BINANCE_PEG_USDT, AssetId.USDC_SOL, AssetId.USDT_SOL -> asset.decimals
    }

    const val BTC_GAP = "\u00A0"

    private val GAP_BETWEEN_DIGITS = Regex("(?<=[0-9])\u00A0(?=[0-9])")

    private fun btc(units: BigInteger): String = (if (units.signum() < 0) "−" else "") + BtcAmount.amount(units)

    fun list(units: BigInteger, asset: AssetId): String = if (asset == AssetId.BTC) BtcAmount.amount(units) else amount(units, asset)

    fun listWithUnit(units: BigInteger, asset: AssetId): String = list(units, asset) + NBSP + asset.symbol

    private fun coin(v: BigDecimal): String {
        val s = v.setScale(8, RoundingMode.DOWN).stripTrailingZeros()
        return if (s.scale() <= 4) group(s.setScale(maxOf(s.scale(), 0))) else group(s.setScale(8), grouped = true)
    }

    private fun token(v: BigDecimal): String = group(v.setScale(2, RoundingMode.DOWN))

    fun plain(text: String): String = text.replace(GAP_BETWEEN_DIGITS, "")

    fun toDecimal(units: BigInteger, asset: AssetId): BigDecimal = BigDecimal(units, asset.decimals)

    const val NBSP = "\u00A0"

    const val LESS = "<" + NBSP

    fun amount(units: BigInteger, asset: AssetId): String = when (asset) {
        AssetId.BTC -> btc(units)
        AssetId.SOL, AssetId.BNB, AssetId.ETH, AssetId.TRX -> lessOr(units, asset) { short(toDecimal(units, asset), shownDecimals(asset)) }
        AssetId.USDT_ETH, AssetId.USDC_ETH, AssetId.USDT_TRON, AssetId.BINANCE_PEG_USDC, AssetId.BINANCE_PEG_USDT, AssetId.USDC_SOL, AssetId.USDT_SOL -> lessOr(units, asset) { token(toDecimal(units, asset)) }
    }

    private inline fun lessOr(units: BigInteger, asset: AssetId, shown: () -> String): String =
        if (isLess(units, asset)) LESS + BigDecimal.ONE.movePointLeft(shownDecimals(asset)).toPlainString() else shown()

    private fun short(v: BigDecimal, digits: Int): String =
        v.setScale(digits, RoundingMode.DOWN).stripTrailingZeros().let { group(it.setScale(maxOf(it.scale(), 0))) }

    fun isLess(units: BigInteger, asset: AssetId): Boolean =
        units.signum() > 0 && toDecimal(units, asset).setScale(shownDecimals(asset), RoundingMode.DOWN).signum() == 0

    fun amountWithUnit(units: BigInteger, asset: AssetId): String = amount(units, asset) + NBSP + asset.symbol

    fun ethHave(wei: BigInteger): String = amountWithUnit(wei, AssetId.ETH)

    fun typeable(units: BigInteger, asset: AssetId): BigInteger {
        val drop = BigInteger.TEN.pow(asset.decimals - typedDecimals(asset))
        return units / drop * drop
    }

    fun input(units: BigInteger, asset: AssetId): String =
        if (units.signum() == 0) "0" else toDecimal(typeable(units, asset), asset).stripTrailingZeros().toPlainString()

    fun usdValue(units: BigInteger, asset: AssetId, answer: BigInteger?): BigDecimal? = answer?.let { p ->
        if (asset.stable && p == StablePrice.ONE) toDecimal(units, asset) else BigDecimal(units * p, asset.decimals + 8)
    }

    fun usdValue(units: BigInteger, asset: AssetId, prices: UsdPrices): BigDecimal? = usdValue(units, asset, prices.answer(asset))

    fun usdValue(amount: BigDecimal, asset: AssetId, prices: UsdPrices): BigDecimal? = prices.answer(asset)?.let { p ->
        if (asset.stable && p == StablePrice.ONE) amount else amount * BigDecimal(p, 8)
    }

    fun feeBtc(sat: BigInteger): String = amount(sat, AssetId.BTC) + " BTC"

    fun feeEth(wei: BigInteger): String = amount(wei, AssetId.ETH) + " ETH"

    fun solCost(lamports: BigInteger): String =
        toDecimal(lamports, AssetId.SOL).setScale(6, RoundingMode.CEILING).stripTrailingZeros().toPlainString() + " SOL"

    fun feeIsUnder(wei: BigInteger): Boolean = isLess(wei, AssetId.ETH)

    const val USD = "$"

    fun usd(value: BigDecimal, symbol: String = USD): String {
        val v = usdCents(value)
        if (value.signum() > 0 && v.signum() == 0) return LESS + symbol + "0.01"
        return (if (v.signum() < 0) "−" else "") + symbol + group(v.abs())
    }

    fun usdCents(value: BigDecimal): BigDecimal = value.setScale(2, RoundingMode.DOWN)

    fun usdTotal(values: List<BigDecimal?>, symbol: String = USD): String {
        val counted = values.filterNotNull()
        val cents = counted.fold(BigDecimal.ZERO.setScale(2)) { sum, v -> sum + usdCents(v) }
        if (cents.signum() == 0 && counted.any { it.signum() > 0 }) return LESS + symbol + "0.01"
        return usd(cents, symbol)
    }

    private fun group(v: BigDecimal, grouped: Boolean = false): String {
        val plain = v.toPlainString()
        val neg = plain.startsWith("-")
        val digits = plain.removePrefix("-")
        val int = digits.substringBefore('.')
        var frac = digits.substringAfter('.', "")
        if (grouped && frac.length > 4) frac = frac.chunked(4).joinToString(BTC_GAP)
        val grouped = int.reversed().chunked(3).joinToString(",").reversed()
        return (if (neg) "−" else "") + grouped + (if (frac.isEmpty()) "" else ".$frac")
    }

    sealed interface Parsed {
        data class Ok(val units: BigInteger) : Parsed
        data object Empty : Parsed
        data object Invalid : Parsed

        data class TooPrecise(val maxDigits: Int) : Parsed
    }

    fun exact(units: BigInteger, asset: AssetId): String = when (asset) {
        AssetId.USDC_ETH, AssetId.USDT_ETH, AssetId.USDT_TRON, AssetId.BINANCE_PEG_USDC, AssetId.BINANCE_PEG_USDT, AssetId.USDC_SOL, AssetId.USDT_SOL -> group(toDecimal(units, asset).stripTrailingZeros())
        AssetId.BTC -> btc(units)
        AssetId.SOL, AssetId.TRX -> toDecimal(units, asset).stripTrailingZeros().let { group(it.setScale(maxOf(it.scale(), 0))) }
        AssetId.BNB -> group(toDecimal(units, asset).stripTrailingZeros(), grouped = true)
        AssetId.ETH -> if (units == typeable(units, asset)) coin(toDecimal(units, asset)) else group(toDecimal(units, asset).stripTrailingZeros(), grouped = true)
    }

    fun exactWithUnit(units: BigInteger, asset: AssetId): String = exact(units, asset) + " " + asset.symbol

    fun detail(units: BigInteger, asset: AssetId): String = when (asset) {
        AssetId.USDC_ETH, AssetId.USDT_ETH, AssetId.USDT_TRON, AssetId.BINANCE_PEG_USDC, AssetId.BINANCE_PEG_USDT, AssetId.USDC_SOL, AssetId.USDT_SOL ->
            toDecimal(units, asset).stripTrailingZeros().let { group(it.setScale(maxOf(it.scale(), 2))) }
        AssetId.BNB, AssetId.ETH -> if (detailIsLess(units, asset)) LESS + coin(BigDecimal.ONE.movePointLeft(DETAIL_ETH_DECIMALS)) else coin(toDecimal(units, asset))
        AssetId.SOL -> exact(units, asset)
        AssetId.TRX -> if (detailIsLess(units, asset)) LESS + BigDecimal.ONE.movePointLeft(DETAIL_TRX_DECIMALS).toPlainString() else short(toDecimal(units, asset), DETAIL_TRX_DECIMALS)
        AssetId.BTC -> btc(units)
    }

    const val DETAIL_ETH_DECIMALS = 8

    const val DETAIL_TRX_DECIMALS = 4

    fun detailIsLess(units: BigInteger, asset: AssetId): Boolean {
        val cut = when (asset) {
            AssetId.BNB, AssetId.ETH -> DETAIL_ETH_DECIMALS
            AssetId.SOL -> return false
            AssetId.TRX -> DETAIL_TRX_DECIMALS
            AssetId.BTC, AssetId.USDT_ETH, AssetId.USDC_ETH, AssetId.USDT_TRON, AssetId.BINANCE_PEG_USDC, AssetId.BINANCE_PEG_USDT, AssetId.USDC_SOL, AssetId.USDT_SOL -> return false
        }
        return units.signum() > 0 && toDecimal(units, asset).setScale(cut, RoundingMode.DOWN).signum() == 0
    }

    fun detailWithUnit(units: BigInteger, asset: AssetId): String = detail(units, asset) + NBSP + asset.symbol

    fun wrappable(text: String): String = GAP_BETWEEN_DIGITS.replace(text, " ")

    const val DETAIL_USD_DIGITS = 4

    private val CENT = BigDecimal("0.01")

    private const val STABLE_USD_DIGITS = 6

    fun usdDetail(value: BigDecimal, stable: Boolean = false, symbol: String = USD): String {
        val a = value.abs()
        val v = when {
            a.signum() == 0 -> BigDecimal.ZERO.setScale(2)
            a >= BigDecimal.ONE || (!stable && a >= CENT) -> a.setScale(2, RoundingMode.DOWN)
            else -> {
                val cut = if (stable) a.setScale(minOf(a.scale(), STABLE_USD_DIGITS), RoundingMode.DOWN) else a.setScale(a.scale() - a.precision() + DETAIL_USD_DIGITS, RoundingMode.DOWN)
                cut.stripTrailingZeros().let { it.setScale(maxOf(it.scale(), 2)) }
            }
        }
        return (if (value.signum() < 0) "−" else "") + symbol + group(v)
    }

    fun review(units: BigInteger, asset: AssetId): String = when (asset) {
        AssetId.SOL, AssetId.BNB, AssetId.BINANCE_PEG_USDT, AssetId.BINANCE_PEG_USDC -> exact(units, asset)
        AssetId.ETH, AssetId.TRX -> amount(units, asset)
        AssetId.BTC, AssetId.USDT_ETH, AssetId.USDC_ETH, AssetId.USDT_TRON, AssetId.USDC_SOL, AssetId.USDT_SOL -> if (isLess(units, asset)) amount(units, asset) else exact(units, asset)
    }

    fun reviewWithUnit(units: BigInteger, asset: AssetId): String = review(units, asset) + " " + asset.symbol

    val MAX_UNITS: BigInteger = BigInteger.ONE.shiftLeft(256) - BigInteger.ONE

    private val AMBIGUOUS = Regex("""0*[1-9][0-9]*,[0-9]{3}""")
    private val NUMBER = Regex("""[0-9]*\.?[0-9]*""")

    fun parse(text: String, asset: AssetId): Parsed {
        val raw = text.trim()
        if (AMBIGUOUS.matches(raw)) return Parsed.Invalid
        val t = raw.replace(',', '.')
        if (t.isEmpty()) return Parsed.Empty
        if (!t.matches(NUMBER) || t == ".") return Parsed.Invalid
        val frac = t.substringAfter('.', "")
        if (frac.length > typedDecimals(asset)) return Parsed.TooPrecise(typedDecimals(asset))
        val units = BigDecimal(t).movePointRight(asset.decimals).toBigIntegerExact()
        return if (units > MAX_UNITS) Parsed.Invalid else Parsed.Ok(units)
    }
}
