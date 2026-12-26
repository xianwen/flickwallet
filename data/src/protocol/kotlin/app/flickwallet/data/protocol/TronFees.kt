package app.flickwallet.data.protocol

import java.math.BigInteger

class Prices(val energy: Long, val bandwidth: Long, val creation: Long, val activation: Long) {
    val valid get() = energy >= 0 && bandwidth >= 0 && creation >= 0 && activation >= 0
}

class Resources(val staked: Long, val free: Long, val energy: Long)

sealed interface Cost {
    enum class Refusal : Cost { UNKNOWN, HIGH, TOKEN, NATIVE, FEE }

    class Estimate private constructor(
        val units: BigInteger,
        val bandwidth: Long,
        val activation: Long,
        val energy: Long,
        val limit: Long,
    ) : Cost {
        companion object {
            fun calculate(
                token: Boolean, activated: Boolean, balance: Long, tokens: BigInteger, amount: BigInteger?,
                prices: Prices, resources: Resources, energyUsed: Long?, maxFeeLimit: Long,
            ): Cost {
                if (!prices.valid) return Refusal.UNKNOWN
                val bytes = if (token) TronProfile.TRC20_BYTES else TronProfile.TRX_BYTES
                val bandwidth: Long
                val activation: Long
                if (!token && !activated) {
                    bandwidth = 0
                    activation = Math.addExact(prices.activation, if (resources.staked >= bytes) 0 else prices.creation)
                } else {
                    bandwidth = if (resources.staked >= bytes || resources.free >= bytes) 0
                        else Math.multiplyExact(bytes, prices.bandwidth)
                    activation = 0
                }
                var limit = 0L
                var energy = 0L
                if (token) {
                    val used = energyUsed ?: return if (tokens.signum() > 0) Refusal.UNKNOWN else Refusal.TOKEN
                    val withMargin = Math.multiplyExact(used, 100 + TronProfile.ENERGY_MARGIN_PERCENT) / 100
                    limit = Math.multiplyExact(withMargin, prices.energy)
                    if (limit > maxFeeLimit) return Refusal.HIGH
                    energy = Math.multiplyExact((used - resources.energy).coerceAtLeast(0), prices.energy)
                }
                val worst = Math.addExact(Math.addExact(bandwidth, activation), if (token) limit else energy)
                val units = if (token) {
                    val n = amount ?: tokens
                    if (n.signum() <= 0 || n > tokens) return Refusal.TOKEN
                    if (balance < worst) return Refusal.FEE
                    n
                } else {
                    val n = amount ?: BigInteger.valueOf(balance - worst)
                    if (n.signum() <= 0 || n.bitLength() > 63 || n.toLong() > balance - worst) return Refusal.NATIVE
                    n
                }
                if (units.bitLength() > 63) return Refusal.TOKEN
                return Estimate(units, bandwidth, activation, energy, limit)
            }
        }
    }
}
