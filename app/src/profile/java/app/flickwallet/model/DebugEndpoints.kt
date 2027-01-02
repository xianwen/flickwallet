package app.flickwallet.model

import java.io.File
import app.flickwallet.core.Network
import app.flickwallet.core.security.KeyVault
import app.flickwallet.data.model.EndpointConfig

import app.flickwallet.data.btc.BtcIndexer
import app.flickwallet.data.model.EndpointKind
import app.flickwallet.data.model.SolanaNetwork
import app.flickwallet.data.model.TronNetwork
import app.flickwallet.data.price.PricePair
import app.flickwallet.data.price.PriceSource
import app.flickwallet.data.history.HistoryHostConfig
object DebugEndpoints {
    fun bnbEndpoints(defaults: List<EndpointConfig>) = if (benchRpc == null) defaults
        else listOf(defaults.first().copy(httpUrl = "http://127.0.0.1:9"))

    fun solanaNetwork(default: SolanaNetwork): SolanaNetwork = default

    const val noAuthVault: Boolean = false
    const val allowScreenshots: Boolean = false

    private val benchRpc: String? by lazy {
        runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.flick.bench.rpc") as String
        }.getOrNull()?.takeIf { it.startsWith("http://10.0.2.2:") || it.startsWith("http://127.0.0.1:") }
    }

    fun override(defaults: List<EndpointConfig>): List<EndpointConfig> {
        val url = benchRpc ?: return defaults
        return listOf(EndpointConfig("bench", url, url.replaceFirst("http", "ws"), EndpointKind.DEFAULT, 100, 1_000, 1_000.0, 1_000))
    }

    @Suppress("UNUSED_PARAMETER")
    fun vault(dir: File, walletId: Long = 1): KeyVault? = null

    private val benchHistory: String? by lazy {
        runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.flick.bench.history") as String
        }.getOrNull()?.takeIf { it.startsWith("http://10.0.2.2:") || it.startsWith("http://127.0.0.1:") }
    }

    fun historyEnabled(): Boolean = benchRpc == null || benchHistory != null

    fun network(default: Network): Network = if (benchRpc != null && runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.flick.bench.network") as String
    }.getOrNull() == "testnet") Network.TESTNET else default
    fun testUsdt(): String? = if (benchRpc == null) null else runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.flick.bench.usdt") as String
    }.getOrNull()?.takeIf { Regex("^0x[0-9a-fA-F]{40}$").matches(it) }

    fun showUsd(): Boolean = benchRpc != null && runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.flick.bench.usd") as String
    }.getOrNull() == "1"

    fun historyHosts(default: List<HistoryHostConfig>): List<HistoryHostConfig> =
        benchHistory?.let { listOf(HistoryHostConfig.blockscout(it)) } ?: default

    @Suppress("UNUSED_PARAMETER")
    fun btcIndexer(default: BtcIndexer): BtcIndexer = default

    fun tronNetwork(default: TronNetwork): TronNetwork = default

    fun priceRoutes(default: Map<PricePair, List<PriceSource>>): Map<PricePair, List<PriceSource>> = default

    suspend fun updateLatest(default: suspend () -> String): String = default()
}
