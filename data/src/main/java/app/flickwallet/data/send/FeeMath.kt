package app.flickwallet.data.send

import java.math.BigDecimal
import java.math.BigInteger
import app.flickwallet.core.ChainKind
import app.flickwallet.data.format.SpamRules
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.Counterparty
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus

import app.flickwallet.data.json.JsonValue
enum class Speed(val label: String) { SLOW("Slow"), NORMAL("Normal"), FAST("Fast") }

data class FeeOption(
    val speed: Speed,
    val maxPriorityFeePerGas: BigInteger,
    val maxFeePerGas: BigInteger,
    val gasLimit: Long,
    val expectedCost: BigInteger,
    val maxCost: BigInteger,
    val wait: EthWait? = null,
)

enum class EthWait(val text: String, val spoken: String) {
    ABOUT_15_SEC("~15 sec", "about 15 seconds"),
    ABOUT_30_SEC("~30 sec", "about 30 seconds"),
    ONE_MIN_OR_MORE("1 min or more", "1 minute or more"),
}

data class OldFees(val maxFeePerGas: BigInteger, val maxPriorityFeePerGas: BigInteger)

object FeeMath {
    private val GWEI_FLOOR = BigInteger.valueOf(1)
    private val GWEI = BigInteger.TEN.pow(9)

    const val MAX_GAS_LIMIT = 500_000L

    val MAX_PRIORITY_WEI: BigInteger = BigInteger.valueOf(100) * GWEI

    val MAX_FEE_PER_GAS_WEI: BigInteger = BigInteger.valueOf(1_000) * GWEI

    val PRIORITY_CLAMP_WEI: BigInteger = BigInteger.valueOf(50) * GWEI

    val FEE_WARN_WEI: BigInteger = BigInteger.valueOf(5) * BigInteger.TEN.pow(15)

    const val HIGH_FEE_PERCENT_CAP = 1_000

    const val FULL_BLOCKS = 5

    const val FULL_RATIO = 0.9

    fun gasUsedRatios(history: JsonValue): List<Double>? = runCatching {
        history["gasUsedRatio"].arr.map { v -> requireNotNull((v as? JsonValue.Num)?.raw?.toDoubleOrNull()?.takeIf { it in 0.0..1.0 }) }
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    fun blocksFull(gasUsedRatios: List<Double>): Boolean = gasUsedRatios.count { it >= FULL_RATIO } >= FULL_BLOCKS

    fun wait(speed: Speed, full: Boolean): EthWait = if (!full) EthWait.ABOUT_15_SEC else when (speed) {
        Speed.FAST -> EthWait.ABOUT_15_SEC
        Speed.NORMAL -> EthWait.ABOUT_30_SEC
        Speed.SLOW -> EthWait.ONE_MIN_OR_MORE
    }

    fun priorities(rewards: List<List<BigInteger>>): List<BigInteger> = (0 until 3).map { k ->
        val col = rewards.mapNotNull { it.getOrNull(k) }.sorted()
        if (col.isEmpty()) GWEI_FLOOR else col[col.size / 2].max(GWEI_FLOOR).min(PRIORITY_CLAMP_WEI)
    }

    fun gasLimit(estimate: Long): Long = if (estimate > (Long.MAX_VALUE - 9) / 12) Long.MAX_VALUE else maxOf(21_000L, (estimate * 12 + 9) / 10)

    fun overHardCaps(gasLimit: Long, options: List<FeeOption>): Boolean =
        gasLimit > MAX_GAS_LIMIT || options.any { it.maxPriorityFeePerGas > MAX_PRIORITY_WEI || it.maxFeePerGas > MAX_FEE_PER_GAS_WEI }

    fun feeAboveWarn(expectedCostWei: BigInteger): Boolean = expectedCostWei > FEE_WARN_WEI

    fun options(baseFee: BigInteger, rewards: List<List<BigInteger>>, gasLimit: Long, replacing: OldFees? = null, gasUsedRatios: List<Double>? = null): List<FeeOption> {
        val prio = priorities(rewards)
        val full = gasUsedRatios?.let { blocksFull(it) }
        val gas = BigInteger.valueOf(gasLimit)
        val raw = Speed.entries.mapIndexed { i, speed ->
            var priority = prio[i]
            var maxFee = baseFee.shiftLeft(1) + priority
            if (replacing != null) {
                priority = priority.max(bump(replacing.maxPriorityFeePerGas))
                maxFee = maxFee.max(bump(replacing.maxFeePerGas)).max(priority)
            }
            val effective = (baseFee + priority).min(maxFee)
            FeeOption(speed, priority, maxFee, gasLimit, gas * effective, gas * maxFee, full?.let { wait(speed, it) })
        }
        if (replacing == null) return raw
        return raw.filterIndexed { i, o ->
            raw.drop(i + 1).none { it.maxFeePerGas == o.maxFeePerGas && it.maxPriorityFeePerGas == o.maxPriorityFeePerGas }
        }
    }

    fun bump(v: BigInteger): BigInteger = (v * BigInteger.valueOf(1125) + BigInteger.valueOf(999)) / BigInteger.valueOf(1000)

    fun spendableForSend(asset: AssetId, balance: BigInteger, activity: List<TxRow>): BigInteger {
        val inFlight = activity.filter {
            it.direction == Direction.OUT && it.logIndex == -1L && (it.status == TxStatus.SIGNED || it.status == TxStatus.PENDING)
        }
        val sending = inFlight.filter { it.asset == asset }.sumOf { it.amount }
        val feeReserve = if (asset != AssetId.ETH) BigInteger.ZERO else inFlight.sumOf {
            (it.maxFee ?: BigInteger.ZERO) * BigInteger.valueOf(it.gasLimit ?: 0)
        }
        return (balance - sending - feeReserve).max(BigInteger.ZERO)
    }

    fun ethMax(spendableWei: BigInteger, fast: FeeOption): BigInteger = (spendableWei - fast.maxCost).max(BigInteger.ZERO)

    fun ethLeftAfter(ethSpendable: BigInteger, amountWei: BigInteger, option: FeeOption): BigInteger =
        ethSpendable - amountWei - option.maxCost

    fun highFeePercent(feeWei: BigInteger, amountWei: BigInteger?, feeUsd: BigDecimal?, amountUsd: BigDecimal?): Int? {
        val pct: BigInteger = when {
            amountUsd != null && feeUsd != null && amountUsd.signum() > 0 ->
                feeUsd.multiply(BigDecimal(100)).divide(amountUsd, 0, java.math.RoundingMode.HALF_UP).toBigInteger()
            amountWei != null && amountWei.signum() > 0 -> (feeWei * BigInteger.valueOf(100) + amountWei / BigInteger.TWO) / amountWei
            else -> return null
        }
        val over20 = feeUsd != null && feeUsd > BigDecimal(20)
        return if (pct > BigInteger.TEN || over20) pct.min(BigInteger.valueOf(HIGH_FEE_PERCENT_CAP.toLong())).toInt() else null
    }
}

object LookAlike {
    const val EDGE = 4

    fun same(a: String, b: String, chain: ChainKind): Boolean = SpamRules.norm(a, chain) == SpamRules.norm(b, chain)

    fun match(to: String, known: Collection<String>, chain: ChainKind): String? {
        if (known.any { same(it, to, chain) }) return null
        val key = SpamRules.key(to, chain) ?: return null
        return known.firstOrNull { SpamRules.key(it, chain) == key }
    }

    fun trusted(counterparties: Collection<Counterparty>, own: Collection<String>): List<String> =
        counterparties.filter { it.sentTo }.map { it.address } + own

    fun differingGroups(a: String, b: String, chain: ChainKind): List<Int> {
        fun c(x: String) = SpamRules.norm(x, chain)
        val x = c(a).chunked(4)
        val y = c(b).chunked(4)
        return (0 until maxOf(x.size, y.size)).filter { x.getOrNull(it) != y.getOrNull(it) }
    }
}
