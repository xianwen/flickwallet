package app.flickwallet.model

import java.io.File
import app.flickwallet.core.Network
import app.flickwallet.core.security.KeyVault
import app.flickwallet.data.model.EndpointConfig

import app.flickwallet.data.btc.BtcIndexer
import app.flickwallet.data.model.SolanaNetwork
import app.flickwallet.data.model.TronNetwork
import app.flickwallet.data.price.PricePair
import app.flickwallet.data.price.PriceSource
import app.flickwallet.data.history.HistoryHostConfig
object DebugEndpoints {
    fun bnbEndpoints(defaults: List<EndpointConfig>) = defaults

    fun solanaNetwork(default: SolanaNetwork): SolanaNetwork = default

    const val noAuthVault: Boolean = false
    const val allowScreenshots: Boolean = false

    fun override(defaults: List<EndpointConfig>): List<EndpointConfig> = defaults

    @Suppress("UNUSED_PARAMETER")
    fun vault(dir: File, walletId: Long = 1): KeyVault? = null

    fun network(default: Network): Network = default

    fun historyEnabled(): Boolean = true
    fun testUsdt(): String? = null

    fun showUsd(): Boolean = false

    fun historyHosts(default: List<HistoryHostConfig>): List<HistoryHostConfig> = default

    @Suppress("UNUSED_PARAMETER")
    fun btcIndexer(default: BtcIndexer): BtcIndexer = default

    fun tronNetwork(default: TronNetwork): TronNetwork = default

    fun priceRoutes(default: Map<PricePair, List<PriceSource>>): Map<PricePair, List<PriceSource>> = default

    suspend fun updateLatest(default: suspend () -> String): String = default()
}
