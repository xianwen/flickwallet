package app.flickwallet.data.format

import java.math.BigInteger
import app.flickwallet.data.model.AssetId

import app.flickwallet.data.price.UsdPrices
object AccountPick {
    private val ORDER = listOf(AssetId.ETH, AssetId.USDC_ETH, AssetId.USDT_ETH)

    fun amount(balances: Map<AssetId, BigInteger>, prices: UsdPrices): String? {
        val nonzero = balances.filter { it.value.signum() > 0 }.toList().sortedBy { rank(it.first) }
        if (nonzero.isEmpty()) return null
        val pick = if (prices.answer(AssetId.ETH) != null) {
            nonzero.maxWithOrNull(compareBy<Pair<AssetId, BigInteger>> { (a, v) -> Money.usdValue(v, a, prices) }.thenByDescending { rank(it.first) })
        } else {
            nonzero.filter { (a, v) -> !dust(v, a) }
                .maxWithOrNull(compareBy<Pair<AssetId, BigInteger>> { (a, v) -> Money.toDecimal(v, a) }.thenByDescending { rank(it.first) })
                ?: nonzero.first()
        }
        return pick?.let { (a, v) -> Money.amountWithUnit(v, a) }
    }

    private fun dust(v: BigInteger, a: AssetId): Boolean =
        v < BigInteger.TEN.pow(a.decimals - if (a == AssetId.ETH) 4 else 2)

    private fun rank(a: AssetId) = ORDER.indexOf(a).let { if (it < 0) ORDER.size else it }
}
