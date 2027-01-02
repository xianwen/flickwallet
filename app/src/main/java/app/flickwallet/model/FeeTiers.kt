package app.flickwallet.model

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode

import app.flickwallet.core.BtcPlan
import app.flickwallet.data.model.AssetId
object FeeTiers {
    fun <T> shown(tiers: List<T>, rate: (T) -> Any?): List<T> = tiers.filterIndexed { i, t ->
        val r = rate(t) ?: return@filterIndexed true
        tiers.drop(i + 1).none { rate(it) == r }
    }

    fun <T> pick(tiers: List<T>, shown: List<T>, selected: T): T {
        if (selected in shown) return selected
        val i = tiers.indexOf(selected)
        return tiers.drop(i + 1).firstOrNull { it in shown } ?: shown.last()
    }

    fun <T> settle(tiers: List<T>, shown: List<T>, current: T, movedFrom: T?): Pair<T, T?> {
        val wanted = movedFrom?.takeIf { it in tiers } ?: current
        val p = pick(tiers, shown, wanted)
        return p to wanted.takeIf { it != p }
    }

    fun btcSame(plan: BtcPlan?, askedRate: Long?): Any? =
        plan?.let { listOf("plan", it.feeSat, it.amountSat) } ?: askedRate?.let { listOf("rate", it) }

    fun satPerVb(feeSat: Long, vbytes: Long): Long =
        if (vbytes <= 0) 0 else BigDecimal(feeSat).divide(BigDecimal(vbytes), 0, RoundingMode.HALF_UP).toLong()

    fun satVb(rate: Long): String = "$rate sat/vB"

    fun gwei(costWei: BigInteger, gasLimit: Long): String {
        if (gasLimit <= 0) return "0 gwei"
        val g = BigDecimal(costWei).divide(BigDecimal(gasLimit), 30, RoundingMode.HALF_UP).movePointLeft(9)
        val scale = when {
            g >= BigDecimal(100) -> 0
            g >= BigDecimal.TEN -> 1
            else -> 2
        }
        val s = g.setScale(scale, RoundingMode.HALF_UP).stripTrailingZeros()
        return (if (s.signum() == 0) "0" else s.toPlainString()) + " gwei"
    }

    fun eth6(wei: BigInteger): String = evm6(wei, AssetId.ETH)

    fun evm6(wei: BigInteger, native: AssetId): String {
        require(native == AssetId.ETH || native == AssetId.BNB)
        val nb = "\u00A0"
        if (wei.signum() > 0 && wei < ETH6_FLOOR) return "<${nb}0.000001${nb}${native.symbol}"
        val v = BigDecimal(wei, 18).setScale(6, RoundingMode.UP)
        val text = java.text.DecimalFormat("#,##0.000000", java.text.DecimalFormatSymbols(java.util.Locale.US)).format(v)
        return (if (v.signum() == 0) "0" else text) + nb + native.symbol
    }

    val ETH6_FLOOR: BigInteger = BigInteger.TEN.pow(12)
}
