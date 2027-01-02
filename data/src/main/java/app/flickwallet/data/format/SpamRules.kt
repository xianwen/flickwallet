package app.flickwallet.data.format

import java.math.BigInteger
import app.flickwallet.core.ChainKind
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxRow

import app.flickwallet.data.store.ChainRules
import app.flickwallet.data.price.UsdPrices
import app.flickwallet.data.price.stable
object SpamRules {
    enum class Hidden(val spam: Boolean) { LOOKALIKE(true), TINY(true), UNDER_CENT(false) }

    val CENT: java.math.BigDecimal = java.math.BigDecimal("0.01")

    sealed interface AddressKey {
        class Edges(val fold: (String) -> Boolean, val skip: (String) -> Int) : AddressKey

        data class None(val why: String) : AddressKey
    }

    sealed interface Zero {
        data object Drop : Zero

        data class Keep(val why: String) : Zero
    }

    class ChainRule(val zero: Zero, val key: AddressKey) {
        val zeroIsSpam: Boolean get() = zero == Zero.Drop
    }

    class DustRule(val dustBelow: BigInteger)

    private const val EDGE = 4

    private val ETH_KEY = AddressKey.Edges(fold = { ChainRules.foldsCase(ChainKind.ETH) }) { 2 }
    private val TRON_KEY = AddressKey.Edges(fold = { ChainRules.foldsCase(ChainKind.TRON) }) { 1 }

    private val BECH32 = listOf("bcrt1", "bc1", "tb1")

    fun btcSkip(address: String): Int =
        BECH32.firstOrNull { address.startsWith(it, ignoreCase = true) }?.let { it.length + 1 } ?: 1

    fun bech32(address: String): Boolean = BECH32.any { address.startsWith(it, ignoreCase = true) }

    private val BTC_KEY = AddressKey.Edges(fold = ::bech32, skip = ::btcSkip)

    fun chain(c: ChainKind): ChainRule = when (c) {
        ChainKind.ETH, ChainKind.BNB -> ChainRule(Zero.Drop, ETH_KEY)
        ChainKind.SOLANA -> ChainRule(Zero.Drop, AddressKey.Edges(fold = { false }) { 0 })
        ChainKind.TRON -> ChainRule(Zero.Drop, TRON_KEY)
        ChainKind.BTC -> ChainRule(
            Zero.Keep("a chain-read Bitcoin self-transfer may store a net amount of 0, and a Bitcoin row cannot be a third party's zero transfer"),
            BTC_KEY,
        )
    }

    fun dust(a: AssetId): DustRule = when (a) {
        AssetId.BNB, AssetId.ETH -> DustRule(units("0.001", a))
        AssetId.USDC_ETH, AssetId.USDT_ETH, AssetId.USDT_TRON, AssetId.BINANCE_PEG_USDC, AssetId.BINANCE_PEG_USDT, AssetId.USDC_SOL, AssetId.USDT_SOL -> DustRule(units("1.00", a))
        AssetId.TRX -> DustRule(units("5", a))
        AssetId.SOL -> DustRule(units("0.01", a))
        AssetId.BTC -> DustRule(BigInteger.valueOf(3_000))
    }

    fun tinyBelow(a: AssetId): BigInteger? {
        val hidden = a.decimals - Money.shownDecimals(a)
        return if (hidden <= 0) null else BigInteger.TEN.pow(hidden)
    }

    private fun units(decimal: String, a: AssetId): BigInteger = java.math.BigDecimal(decimal).movePointRight(a.decimals).toBigIntegerExact()

    fun dropAtWrite(row: TxRow): Boolean =
        row.amount.signum() == 0 && !row.signedHere && chain(row.asset.chain).zeroIsSpam

    fun isDust(row: TxRow): Boolean = row.direction == Direction.IN && row.amount < dust(row.asset).dustBelow

    val dustSql: String by lazy {
        AssetId.entries.joinToString(" OR ", "(direction = 'IN' AND (", "))") { a ->
            val n = dust(a).dustBelow.toString()
            "(asset = '${a.name}' AND (length(amount) < ${n.length} OR (length(amount) = ${n.length} AND amount < '$n')))"
        }
    }

    fun centUnits(a: AssetId, prices: UsdPrices?): BigInteger? {
        val p = prices?.answer(a)?.takeIf { it.signum() > 0 } ?: return null
        val scaled = CENT.movePointRight(a.decimals).let { if (a.stable && p == app.flickwallet.data.price.StablePrice.ONE) it else it.movePointRight(8).divide(java.math.BigDecimal(p), 0, java.math.RoundingMode.CEILING) }
        return scaled.setScale(0, java.math.RoundingMode.CEILING).toBigIntegerExact()
    }

    fun underCent(row: TxRow, prices: UsdPrices?): Boolean {
        if (row.direction != Direction.IN || row.amount.signum() <= 0 || prices == null) return false
        val v = Money.usdValue(row.amount, row.asset, prices) ?: return false
        return v < CENT
    }

    fun hideBelow(a: AssetId, prices: UsdPrices?): BigInteger = centUnits(a, prices)?.let { maxOf(it, dust(a).dustBelow) } ?: dust(a).dustBelow

    fun isCandidate(row: TxRow, prices: UsdPrices?): Boolean = row.direction == Direction.IN && row.amount < hideBelow(row.asset, prices)

    fun candidateSql(prices: UsdPrices?): String =
        AssetId.entries.joinToString(" OR ", "(direction = 'IN' AND (", "))") { a ->
            val n = hideBelow(a, prices).toString()
            "(asset = '${a.name}' AND (length(amount) < ${n.length} OR (length(amount) = ${n.length} AND amount < '$n')))"
        }

    fun key(address: String, chain: ChainKind): String? = when (val k = chain(chain).key) {
        is AddressKey.None -> null
        is AddressKey.Edges -> address.drop(k.skip(address)).takeIf { it.length >= EDGE * 2 }
            ?.let { s -> (s.take(EDGE) + ":" + s.takeLast(EDGE)).let { if (k.fold(address)) it.lowercase() else it } }
    }

    fun norm(address: String, chain: ChainKind): String = when (val k = chain(chain).key) {
        is AddressKey.Edges -> if (k.fold(address)) address.lowercase() else address
        is AddressKey.None -> address
    }

    class Refs(val chain: ChainKind, val paidKeys: Set<String>, val paid: Set<String>, val own: Set<String>, val unproven: Set<String> = emptySet()) {
        fun known(address: String): Boolean = norm(address, chain).let { it in paid || it in own }

        companion object {
            fun of(chain: ChainKind, paid: Collection<String>, own: Collection<String>, unproven: Collection<String> = emptyList()): Refs {
                val p = paid.mapTo(HashSet()) { norm(it, chain) }
                val o = own.mapTo(HashSet()) { norm(it, chain) }
                return Refs(chain, (paid + own).mapNotNullTo(HashSet()) { key(it, chain) }, p, o, unproven.mapTo(HashSet()) { norm(it, chain) })
            }
        }
    }

    fun reason(row: TxRow, refs: Refs, prices: UsdPrices? = null): Hidden? =
        spamReason(row, refs) ?: Hidden.UNDER_CENT.takeIf { underCent(row, prices) }

    private fun spamReason(row: TxRow, refs: Refs): Hidden? {
        if (!isDust(row)) return null
        val from = row.counterparty ?: return null
        if (refs.known(from)) return null
        key(from, row.asset.chain)?.let { if (it in refs.paidKeys) return Hidden.LOOKALIKE }
        val tiny = tinyBelow(row.asset)
        return if (tiny != null && row.amount < tiny && norm(from, row.asset.chain) !in refs.unproven) Hidden.TINY else null
    }
}
