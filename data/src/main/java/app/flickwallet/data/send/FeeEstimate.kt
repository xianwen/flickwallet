package app.flickwallet.data.send

import java.math.BigDecimal
import java.math.BigInteger
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.model.Hex

data class FeeEstimate(
    val perGas: List<BigInteger>,
    val atMs: Long,
) {
    fun usd(gas: Long, ethUsdAnswer: BigInteger): List<BigDecimal> =
        perGas.map { BigDecimal(it * BigInteger.valueOf(gas) * ethUsdAnswer, 18 + 8) }

    fun encode(): String = (listOf(atMs.toString()) + perGas.map { it.toString() }).joinToString("|")

    companion object {
        const val ETH_GAS = 21_000L
        const val TOKEN_GAS = 65_000L

        fun decode(s: String?): FeeEstimate? = runCatching {
            val p = s!!.split('|')
            require(p.size == 4)
            FeeEstimate(p.drop(1).map { BigInteger(it) }, p[0].toLong())
        }.getOrNull()

        fun of(history: JsonValue, nowMs: Long): FeeEstimate {
            val baseFee = history["baseFeePerGas"].arr.map { Hex.quantity(it.string) }.last()
            val rewards = history["reward"].arr.map { row -> row.arr.map { Hex.quantity(it.string) } }
            val options = FeeMath.options(baseFee, rewards, ETH_GAS)
            return FeeEstimate(options.map { it.expectedCost.divide(BigInteger.valueOf(ETH_GAS)) }, nowMs)
        }
    }
}
