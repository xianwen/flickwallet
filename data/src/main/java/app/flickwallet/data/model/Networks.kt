package app.flickwallet.data.model

import app.flickwallet.data.protocol.EthProfile
import app.flickwallet.data.protocol.TronProfile
import app.flickwallet.core.ChainKind
import app.flickwallet.core.Network
import app.flickwallet.data.net.HostCaps
import app.flickwallet.data.net.RateWindow

import app.flickwallet.data.chain.tron.TronHost
import app.flickwallet.sync.Routes
import app.flickwallet.data.history.HistoryHostConfig
enum class AssetId(val symbol: String, val decimals: Int, val chain: ChainKind) {
    BTC("BTC", 8, ChainKind.BTC),
    ETH("ETH", 18, ChainKind.ETH),

    TRX("TRX", 6, ChainKind.TRON),
    SOL("SOL", 9, ChainKind.SOLANA),
    BNB("BNB", 18, ChainKind.BNB),
    USDT_ETH("USDT", 6, ChainKind.ETH),
    USDC_ETH("USDC", 6, ChainKind.ETH),

    USDT_TRON("USDT", 6, ChainKind.TRON),
    USDC_SOL("USDC", 6, ChainKind.SOLANA),
    USDT_SOL("USDT", 6, ChainKind.SOLANA),
    BINANCE_PEG_USDT("Binance-Peg USDT", 18, ChainKind.BNB),
    BINANCE_PEG_USDC("Binance-Peg USDC", 18, ChainKind.BNB),
    ;

    val token: AssetId get() = when (this) {
        USDT_SOL, USDT_TRON, BINANCE_PEG_USDT -> USDT_ETH
        USDC_SOL, BINANCE_PEG_USDC -> USDC_ETH
        else -> this
    }

    val unit: AssetId get() = members.maxBy { it.decimals }

    fun scaleTo(units: java.math.BigInteger, to: AssetId): java.math.BigInteger {
        require(to.decimals >= decimals) { "$name units cannot be counted in ${to.name} without cutting digits" }
        return units * java.math.BigInteger.TEN.pow(to.decimals - decimals)
    }

    val members: List<AssetId> get() = entries.filter { it.token == token }

    val ticker get() = if (pegged) symbol.substringAfterLast(' ') else symbol
    val pegged get() = this == BINANCE_PEG_USDT || this == BINANCE_PEG_USDC
    val shared: Boolean get() = members.size > 1

    companion object {
        private val LEGACY = mapOf("USDT" to USDT_ETH, "USDC" to USDC_ETH)

        fun stored(name: String): AssetId? = entries.firstOrNull { it.name == name } ?: LEGACY[name]

        fun of(name: String): AssetId = stored(name) ?: throw IllegalArgumentException("No asset $name")

        fun sqlList(chain: ChainKind? = null): String = entries.filter { chain == null || it.chain == chain }.joinToString(",", "(", ")") { "'${it.name}'" }

        fun of(net: EthNetwork, chains: Collection<ChainKind>): List<AssetId> =
            entries.filter { a -> a.chain in chains && (a.chain != ChainKind.BNB || net.network == Network.MAINNET) && (a.chain != ChainKind.ETH || a == ETH || a in net.tokens) }

        fun all(net: EthNetwork): List<AssetId> = of(net, ChainKind.entries)
    }
}

val ChainKind.linesBeforeKey: Boolean
    get() = when (this) {
        ChainKind.ETH, ChainKind.BTC -> true
        ChainKind.TRON, ChainKind.SOLANA, ChainKind.BNB -> false
    }

enum class EndpointKind { DEFAULT, ADDED, OWN }

data class EndpointConfig(
    val id: String,
    val httpUrl: String,
    val wsUrl: String?,
    val kind: EndpointKind,
    val maxBatch: Int,
    val logsRange: Long,
    val ratePerSecond: Double,
    val burst: Int,
    val caps: HostCaps? = null,
) {
    val host: String get() = with(okhttp3.HttpUrl.Companion) { httpUrl.toHttpUrlOrNull()?.host }
        ?: httpUrl.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@').substringBefore(':')

    override fun toString(): String = "EndpointConfig($id, $kind, $host)"
}

data class EthNetwork(
    override val network: Network,
    override val chainId: Long,
    val usdc: String,
    val usdt: String?,
    val ethUsdFeed: String,
    val btcUsdFeed: String? = null,
    val showUsd: Boolean,
    val defaultEndpoints: List<EndpointConfig>,
    val historyHosts: List<HistoryHostConfig>,
    val historyFloorBlock: Long = 0,
) : EvmNetwork {
    override val native get() = AssetId.ETH
    override fun plan(request: app.flickwallet.core.SendRequest) = app.flickwallet.core.CorePlan.Eth(request)

    val displayName: String get() = if (network == Network.MAINNET) "Ethereum mainnet" else "Sepolia testnet"

    val testnetRowValue: String? get() = if (network == Network.MAINNET) null else displayName

    override fun tokenContract(asset: AssetId): String? = when (asset) {
        AssetId.ETH, AssetId.BNB, AssetId.BINANCE_PEG_USDC, AssetId.BINANCE_PEG_USDT -> null
        AssetId.USDC_ETH -> usdc
        AssetId.USDT_ETH -> usdt
        AssetId.BTC, AssetId.TRX, AssetId.USDT_TRON, AssetId.SOL, AssetId.USDC_SOL, AssetId.USDT_SOL -> null
    }

    val tokens: List<AssetId> get() = listOfNotNull(AssetId.USDC_ETH, usdt?.let { AssetId.USDT_ETH })

    companion object {
        const val MULTICALL3 = "0xcA11bde05977b3631167028862bE2a173976CA11"

        private fun endpoints(routes: Routes) = routes.ordered.map {
            val range = checkNotNull(it.range)
            EndpointConfig(it.id, it.url, it.socket, EndpointKind.DEFAULT, range.batch, range.blocks,
                it.budget.requestsPerSecond, it.budget.burst)
        }

        val MAINNET = EthNetwork(
            network = Network.MAINNET,
            chainId = 1,
            usdc = "0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48",
            usdt = "0xdAC17F958D2ee523a2206206994597C13D831ec7",
            ethUsdFeed = "0x5f4eC3Df9cbd43714FE2740f5E3616155c5b8419",
            btcUsdFeed = "0xF4030086522a5bEEa4988F8cA5B36dbC97BeE88c",
            showUsd = true,
            defaultEndpoints = endpoints(EthProfile.mainnet),
            historyHosts = listOf(HistoryHostConfig.routescan("https://api.routescan.io/v2/network/mainnet/evm/1")),
            historyFloorBlock = EthProfile.MAINNET_FLOOR,
        )

        val SEPOLIA = EthNetwork(
            network = Network.TESTNET,
            chainId = 11_155_111,
            usdc = "0x1c7D4B196Cb0C7B01d743Fbc6116a902379C7238",
            usdt = null,
            ethUsdFeed = "0x694AA1769357215DE4FAC081bf1f309aDC325306",
            showUsd = true,
            defaultEndpoints = endpoints(EthProfile.sepolia),
                        historyHosts = listOf(HistoryHostConfig.routescan("https://api.routescan.io/v2/network/testnet/evm/11155111")),
            historyFloorBlock = EthProfile.SEPOLIA_FLOOR,
        )

        fun of(network: Network) = if (network == Network.MAINNET) MAINNET else SEPOLIA
    }
}

data class TronNetwork(
    val network: Network,
    val providers: List<TronProvider>,
    val usdt: String,
    val historyCaps: HostCaps = HostCaps(pauseMs = TronProfile.PAGE_PAUSE_MS),
) {
    val displayName: String get() = if (network == Network.MAINNET) "Tron mainnet" else "Nile testnet"

    fun tokenContract(asset: AssetId): String? = if (asset == AssetId.USDT_TRON) usdt else null

    val assets: List<AssetId> get() = listOf(AssetId.TRX, AssetId.USDT_TRON)

    fun check(knownTokens: List<String>): Boolean = knownTokens == listOf(usdt)

    companion object {
        const val MAINNET_USDT = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"

        const val NILE_USDT = "TXYZopYRdj2D9XRtbG411XZZ3kM5VkAeBf"

        val NODE_CAPS = TronProfile.node.let { HostCaps(ratePerSecond = it.requestsPerSecond, burst = it.burst) }

        val TRONGRID_CAPS = NODE_CAPS.copy(methods = mapOf(TronHost.HISTORY to
            TronProfile.history.let { HostCaps(ratePerSecond = it.requestsPerSecond, burst = it.burst) }))

        private fun providers(routes: Routes) = routes.ordered.map {
            TronProvider(it.id, it.url, historyUrl = it.pages?.let { _ -> it.url },
                caps = if (it.pages == null) NODE_CAPS else TRONGRID_CAPS)
        }

        val MAINNET = TronNetwork(
            Network.MAINNET,
            providers(TronProfile.mainnet),
            MAINNET_USDT,
        )

        val NILE = TronNetwork(
            Network.TESTNET,
            providers(TronProfile.nile),
            NILE_USDT,
        )

        fun of(network: Network) = if (network == Network.MAINNET) MAINNET else NILE
    }
}

data class TronProvider(
    val id: String,
    val url: String,
    val historyUrl: String? = url,
    val caps: HostCaps = TronNetwork.NODE_CAPS,
) {
    val host: String get() = url.substringAfter("://").substringBefore('/').substringBefore(':')

    override fun toString(): String = "TronProvider($id, $host)"
}

data class SolanaNetwork(
    val network: Network,
    val genesis: String,
    val endpoints: List<EndpointConfig>,
    val mints: Map<AssetId, String>,
) {
    companion object {
        private val limits = HostCaps(window = RateWindow(90, 10_000),
            methods = listOf("getTransaction", "getSignaturesForAddress", "getMultipleAccounts", "getSignatureStatuses")
                .associateWith { HostCaps(window = RateWindow(35, 10_000)) })

        private fun endpoint(id: String, host: String, burst: Int = 8) =
            EndpointConfig("sol-$id", "https://$host", null, EndpointKind.DEFAULT, 10, 0, 4.0, burst, limits)

        val MAINNET = SolanaNetwork(
            Network.MAINNET, "5eykt4UsFv8P8NJdTREpY1vzqKqZKvdpKuc147dw2N9d",
            listOf(endpoint("main", "api.mainnet-beta.solana.com"), endpoint("publicnode", "solana-rpc.publicnode.com")),
            mapOf(AssetId.USDC_SOL to "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v",
                AssetId.USDT_SOL to "Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB"),
        )
        val DEVNET = SolanaNetwork(
            Network.TESTNET, "EtWTRABZaYq6iMfeYKouRu166VU2xqa1wcaWoxPkrZBG",
            listOf(endpoint("dev", "api.devnet.solana.com"), endpoint("dev-onfinality", "solana-devnet.api.onfinality.io/public", burst = 5)),
            mapOf(AssetId.USDC_SOL to "4zMMC9srt5Ri5X14GAgXhaHii3GnPAEERYPJgZJDncDU",
                AssetId.USDT_SOL to "H9ERDhrU8KDeXkMna2Lw6hYJT3LSyhvypiktDc6zmoeJ"),
        )
    }
}
