package app.flickwallet.model

import app.flickwallet.core.ChainKind
import app.flickwallet.data.model.EndpointConfig
import app.flickwallet.data.store.WalletRepository

class ActiveWalletRows internal constructor(private val resolve: suspend () -> WalletRepository) {
    suspend fun saveWallet(
        accountIndex: Int?,
        address: String?,
        createdBlock: Long?,
        nowMs: Long,
        name: String? = null,
        groupAddress: String? = null,
    ) =
        resolve().saveWallet(accountIndex, address, createdBlock, nowMs, name, groupAddress)
    suspend fun accountAddress() = resolve().accountAddress()
    suspend fun balances() = resolve().balances()
    suspend fun price(pair: String) = resolve().price(pair)
    suspend fun ownSend(hash: String) = resolve().ownSend(hash)
    suspend fun activity(limit: Int = 200) = resolve().activity(limit)
    suspend fun sentByThisWallet(id: Long) = resolve().sentByThisWallet(id)
    suspend fun bookEvidence(id: Long, network: app.flickwallet.core.Network) = resolve().bookEvidence(id, network)
    suspend fun bookEvidenceByKey(key: String, network: app.flickwallet.core.Network) = resolve().bookEvidenceByKey(key, network)
    suspend fun saveAddedEndpoints(
        list: List<EndpointConfig>,
        chain: ChainKind = ChainKind.ETH,
    ) =
        resolve().saveAddedEndpoints(list, chain)
    suspend fun unreadBlocks() = resolve().unreadBlocks()
    suspend fun putMeta(key: String, value: String) = resolve().putMeta(key, value)
}
