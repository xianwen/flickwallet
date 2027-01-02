package app.flickwallet.data.price

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.store.PriceRow
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.WalletRepository

import app.flickwallet.core.Network
import app.flickwallet.data.rpc.Clock
enum class SourceKind { COINBASE, KRAKEN, CHAINLINK }

data class PricedAsset(
    val asset: AssetId,
    val pair: PricePair,
    val sources: List<SourceKind>,
    val coinbaseProduct: String? = null,
    val krakenPair: String? = null,
    val krakenResultKey: String? = null,
    val chainlinkFeed: (EthNetwork) -> String? = { null },
)

object PriceCatalog {
    val assets: List<PricedAsset> = listOf(
        PricedAsset(
            AssetId.BTC, PricePair.BTC_USD, listOf(SourceKind.COINBASE, SourceKind.KRAKEN, SourceKind.CHAINLINK),
            coinbaseProduct = "BTC-USD", krakenPair = "XBTUSD", krakenResultKey = "XXBTZUSD", chainlinkFeed = { it.btcUsdFeed },
        ),
        PricedAsset(AssetId.ETH, PricePair.ETH_USD, listOf(SourceKind.COINBASE, SourceKind.KRAKEN, SourceKind.CHAINLINK), coinbaseProduct = "ETH-USD", krakenPair = "ETHUSD", krakenResultKey = "XETHZUSD", chainlinkFeed = { it.ethUsdFeed }),
        PricedAsset(AssetId.TRX, PricePair.TRX_USD, listOf(SourceKind.COINBASE, SourceKind.KRAKEN), coinbaseProduct = "TRX-USD", krakenPair = "TRXUSD", krakenResultKey = "TRXUSD"),
        PricedAsset(AssetId.SOL, PricePair.SOL_USD, listOf(SourceKind.KRAKEN, SourceKind.COINBASE), coinbaseProduct = "SOL-USD", krakenPair = "SOLUSD", krakenResultKey = "SOLUSD"),
        PricedAsset(AssetId.BNB, PricePair.BNB_USD, listOf(SourceKind.KRAKEN, SourceKind.COINBASE), coinbaseProduct = "BNB-USD", krakenPair = "BNBUSD", krakenResultKey = "BNBUSD"),
        PricedAsset(AssetId.USDC_ETH, PricePair.USDC_USD, listOf(SourceKind.KRAKEN), krakenPair = "USDCUSD", krakenResultKey = "USDCUSD"),
        PricedAsset(AssetId.USDT_ETH, PricePair.USDT_USD, listOf(SourceKind.KRAKEN, SourceKind.COINBASE), coinbaseProduct = "USDT-USD", krakenPair = "USDTUSD", krakenResultKey = "USDTZUSD"),
    )

    fun of(pair: PricePair): PricedAsset = assets.first { it.pair == pair }
}

class PriceService(
    store: Store,
    net: EthNetwork,
    chainlink: suspend (feed: String) -> PriceQuote?,
    showUsd: Boolean,
    routesOverride: (Map<PricePair, List<PriceSource>>) -> Map<PricePair, List<PriceSource>> = { it },
    coinbase: PriceSource = CoinbaseSource(),
    kraken: PriceSource = KrakenSource(),
    now: () -> Long = Clock.System::nowMs,
) {
    private val table = WalletRepository(store)

    private val routes: Map<PricePair, List<PriceSource>> = routesOverride(
        buildMap {
            fun feed(a: PricedAsset): String? = a.chainlinkFeed(net)?.takeIf { net.network == Network.MAINNET }
            val cl = ChainlinkSource(PriceCatalog.assets.mapNotNull { a -> feed(a)?.let { a.pair to it } }.toMap(), chainlink)
            for (a in PriceCatalog.assets) {
                val kinds = if (showUsd) a.sources else a.sources.filter { it == SourceKind.CHAINLINK }
                val list = kinds.mapNotNull { k ->
                    when (k) {
                        SourceKind.COINBASE -> coinbase.takeIf { a.coinbaseProduct != null }
                        SourceKind.KRAKEN -> kraken.takeIf { a.krakenPair != null }
                        SourceKind.CHAINLINK -> cl.takeIf { feed(a) != null }
                    }
                }
                if (list.isNotEmpty()) put(a.pair, list)
            }
        },
    ).filterKeys { it != PricePair.BNB_USD || net.network == Network.MAINNET }

    private val feed = PriceFeed(routes, save = { pair, row -> table.savePrice(pair.key, row) }, now = now, countedPairs = routes.keys - StablePrice.pairs)

    fun observe(pair: PricePair): Flow<PriceRow?> = table.observePrice(pair.key)

    suspend fun current(pair: PricePair): PriceRow? = table.price(pair.key)

    fun observeRows(): Flow<Map<PricePair, PriceRow?>> =
        kotlinx.coroutines.flow.combine(PricePair.entries.map { p -> observe(p).map { p to it } }) { it.toMap() }.distinctUntilChanged()

    suspend fun currentRows(): Map<PricePair, PriceRow?> = PricePair.entries.associateWith { current(it) }

    suspend fun refresh(): Map<PricePair, String?> = feed.refresh()

    suspend fun savedAtMs(): Long? = routes.keys.filter { it !in StablePrice.pairs }.mapNotNull { current(it)?.readAt }.minOrNull()

    val status: StateFlow<List<PriceSourceStatus>> get() = feed.status

    val order: Map<PricePair, List<String>> get() = feed.order.filterKeys { it !in StablePrice.pairs }
    val sources: List<PriceSource> get() = feed.sources
    suspend fun probe(name: String): PriceSourceStatus? = feed.probe(name)
}
