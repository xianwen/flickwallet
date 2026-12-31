package app.flickwallet.data.format

import java.math.BigDecimal
import java.math.BigInteger

object BtcAmount {
    private const val SATS = 8

    data class Separators(val decimal: Char, val group: String) {
        companion object {
            val APP = Separators('.', ",")
        }
    }

    fun amount(sats: BigInteger, sep: Separators = Separators.APP): String {
        val exact = BigDecimal(sats.abs(), SATS)
        val digits = stripped(exact).scale()
        val shown = when {
            digits <= 2 -> 2
            digits <= 5 -> 5
            else -> SATS
        }
        return grouped(exact.setScale(shown), sep)
    }

    fun grouped(v: BigDecimal, sep: Separators = Separators.APP): String {
        val plain = v.abs().toPlainString()
        val int = plain.substringBefore('.')
        val frac = plain.substringAfter('.', "")
        val intText = int.reversed().chunked(3).joinToString(sep.group.reversed()).reversed()
        return if (frac.isEmpty()) intText else intText + sep.decimal + fraction(frac)
    }

    fun fraction(digits: String): String = buildString {
        digits.forEachIndexed { i, ch ->
            if (i == 2 || i == 5) append(Money.BTC_GAP)
            append(ch)
        }
    }

    val DETAIL_SATS_BELOW: BigInteger = BigInteger.valueOf(1_000_000)

    fun detailSats(sats: BigInteger, sep: Separators = Separators.APP): String? {
        val a = sats.abs()
        if (a.signum() == 0 || a >= DETAIL_SATS_BELOW) return null
        return grouped(BigDecimal(a), sep)
    }

    private fun stripped(v: BigDecimal): BigDecimal = v.stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }
}
