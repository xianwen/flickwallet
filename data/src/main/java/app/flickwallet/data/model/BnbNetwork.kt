package app.flickwallet.data.model

import app.flickwallet.core.Network
import app.flickwallet.core.CorePlan
import app.flickwallet.core.SendRequest
import java.math.BigInteger

enum class BnbAsset(val contract: String?) {
    BNB(null),
    BINANCE_PEG_USDC("0x8AC76a51cc950d9822D68b83fE1Ad97B32Cd580d"),
    BINANCE_PEG_USDT("0x55d398326f99059fF775485246999027B3197955");

    val assetId get() = AssetId.valueOf(name)
    val decimals get() = assetId.decimals
    val chainId get() = BnbNetwork.CHAIN_ID
    fun units(raw: BigInteger) = raw.toBigDecimal(decimals)
}

sealed interface EvmNetwork {
    val network: Network
    val chainId: Long
    val native: AssetId
    fun tokenContract(asset: AssetId): String?
    fun plan(request: SendRequest): CorePlan
}

object BnbNetwork : EvmNetwork {
    override val network = Network.MAINNET
    override val native = AssetId.BNB
    override val chainId get() = CHAIN_ID
    override fun tokenContract(asset: AssetId) = tokens.singleOrNull { it.assetId == asset }?.contract
    override fun plan(request: SendRequest) = CorePlan.Bnb(request)

    const val CHAIN_ID = 56L
    val feeAsset = BnbAsset.BNB
    val tokens = BnbAsset.entries.filter { it.contract != null }

    fun asset(network: Network, chainId: Long, contract: String?): BnbAsset? {
        if (network != Network.MAINNET || chainId != CHAIN_ID) return null
        return BnbAsset.entries.singleOrNull { it.contract.equals(contract, ignoreCase = true) }
    }
}
