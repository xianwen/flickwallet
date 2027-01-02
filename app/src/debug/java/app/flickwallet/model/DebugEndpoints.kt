package app.flickwallet.model

import java.io.File
import app.flickwallet.core.Network
import app.flickwallet.core.security.KeyVault
import app.flickwallet.data.model.EndpointConfig
import app.flickwallet.data.model.EndpointKind

import app.flickwallet.data.btc.BtcIndexer
import app.flickwallet.data.model.SolanaNetwork
import app.flickwallet.data.model.TronNetwork
import app.flickwallet.data.model.TronProvider
import app.flickwallet.data.net.HostCaps
import app.flickwallet.data.price.PricePair
import app.flickwallet.data.price.PriceSource
import app.flickwallet.data.history.HistoryHostConfig
object DebugEndpoints {
    @Volatile var solanaForTest: SolanaNetwork? = null
    @Volatile var bnbForTest: List<EndpointConfig>? = null
    fun bnbEndpoints(defaults: List<EndpointConfig>) = bnbForTest ?: if (rpcUrl == null) defaults
        else listOf(defaults.first().copy(httpUrl = "http://127.0.0.1:9"))

    fun solanaNetwork(default: SolanaNetwork): SolanaNetwork {
        solanaForTest?.let { return it }
        if (rpcUrl == null) return default
        return default.copy(endpoints = listOf(default.endpoints.first().copy(httpUrl = "http://127.0.0.1:9")))
    }

    @Volatile var rpcUrl: String? = null
    @Volatile var historyUrl: String? = null

    fun historyEnabled(): Boolean = rpcUrl == null || historyUrl != null

    fun historyHosts(default: List<HistoryHostConfig>): List<HistoryHostConfig> =
        historyUrl?.let { listOf(HistoryHostConfig.blockscout(it)) } ?: default
    @Volatile var noAuthVault: Boolean = false

    @Volatile var network: Network? = null
    fun network(default: Network): Network = network ?: default
    @Volatile var testUsdt: String? = null
    fun testUsdt(): String? = testUsdt

    @Volatile var showUsdForTest: Boolean = false

    fun showUsd(): Boolean = showUsdForTest

    @Volatile var allowScreenshots: Boolean = false

    fun override(defaults: List<EndpointConfig>): List<EndpointConfig> {
        val url = rpcUrl ?: return defaults
        val ws = if (android.os.Build.FINGERPRINT == "robolectric") null else url.replaceFirst("http", "ws")
        return listOf(EndpointConfig("debug", url, ws, EndpointKind.DEFAULT, 100, 1_000, 1_000.0, 1_000))
    }

    fun vault(dir: File, walletId: Long = 1): KeyVault? = if (noAuthVault) KeyVault.forTesting(dir, walletId) else null

    @Volatile var btcIndexerForTest: BtcIndexer? = null
    @Volatile var priceRoutesForTest: Map<PricePair, List<PriceSource>>? = null

    fun btcIndexer(default: BtcIndexer): BtcIndexer = btcIndexerForTest ?: default

    @Volatile var tronUrlForTest: String? = null

    fun tronNetwork(default: TronNetwork): TronNetwork {
        val url = tronUrlForTest ?: tronUrlFile() ?: return default
        return default.copy(providers = listOf(TronProvider("fake", url, caps = HostCaps(ratePerSecond = 50.0, burst = 50))))
    }

    private fun tronUrlFile(): String? {
        val old = android.os.StrictMode.allowThreadDiskReads()
        return try {
            runCatching { File("/data/local/tmp/flick_tron_url").takeIf { it.canRead() }?.readText()?.trim()?.takeIf { it.startsWith("http") } }.getOrNull()
        } finally {
            android.os.StrictMode.setThreadPolicy(old)
        }
    }

    fun priceRoutes(default: Map<PricePair, List<PriceSource>>): Map<PricePair, List<PriceSource>> =
        priceRoutesForTest ?: if (rpcUrl != null) emptyMap() else default

    @Volatile var updateLatestForTest: (suspend () -> String)? = null

    suspend fun updateLatest(default: suspend () -> String): String {
        updateLatestForTest?.let { return it() }
        if (rpcUrl != null || android.os.Build.FINGERPRINT == "robolectric") throw java.io.IOException("no update feed in tests")
        return default()
    }
}
