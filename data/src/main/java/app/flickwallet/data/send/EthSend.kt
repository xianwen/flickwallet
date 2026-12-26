package app.flickwallet.data.send

import java.math.BigInteger
import app.flickwallet.core.ChainKind
import app.flickwallet.core.CoreFailure
import app.flickwallet.core.CorePlan
import app.flickwallet.core.Network
import app.flickwallet.core.SendRequest
import app.flickwallet.core.Signed
import app.flickwallet.core.SignedTx
import app.flickwallet.core.WalletSecret
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.rpc.BroadcastResult
import app.flickwallet.data.store.TxStatus

class EthSendPlan(
    override val walletId: Long,
    override val accountIndex: Int,
    override val from: String,
    override val to: String,
    override val asset: AssetId,
    override val amount: BigInteger,
    override val network: Network,
    val chainId: Long,
    val token: String?,
    val quote: SendQuote,
    val option: FeeOption,
) : SendPlan {
    override val chain get() = ChainKind.ETH
    override val fee: BigInteger get() = option.expectedCost
    override val validity get() = Validity.Open
    override val replaces: String? get() = quote.replaces?.hash

    override fun core(): CorePlan {
        if (asset != AssetId.ETH && token == null) throw CoreFailure.UnknownToken()
        return CorePlan.Eth(
            SendRequest(
                chainId = chainId, nonce = quote.nonce,
                maxFeePerGas = option.maxFeePerGas, maxPriorityFeePerGas = option.maxPriorityFeePerGas,
                gasLimit = option.gasLimit, from = from, to = to, amount = amount, token = token,
            ),
        )
    }

    private fun key(): List<Any?> = listOf(walletId, accountIndex, from, to, asset, amount, network, chainId, token, quote.copy(replaces = null), quote.replaces?.hash, option)

    override fun equals(other: Any?) = other is EthSendPlan && key() == other.key()

    override fun hashCode() = key().hashCode()

    override fun toString() = "EthSendPlan($asset $amount to $to, nonce ${quote.nonce})"

    companion object {
        fun of(net: EthNetwork, walletId: Long, accountIndex: Int, from: String, to: String, asset: AssetId, amount: BigInteger, network: Network, quote: SendQuote, option: FeeOption) =
            EthSendPlan(walletId, accountIndex, from, to, asset, amount, network, net.chainId, if (asset == AssetId.ETH) null else net.tokenContract(asset), quote, option)
    }
}

class EthSendAdapter(private val service: SendService) : SendAdapter<EthSendPlan> {
    override val chain get() = ChainKind.ETH

    override suspend fun signAndStore(secret: WalletSecret, plan: EthSendPlan, nowMs: Long): Signed =
        service.signAndStore(secret, plan.accountIndex, plan.asset, plan.to, plan.amount, plan.quote, plan.option, nowMs).let { Signed(it.hash, it.raw) }

    override suspend fun verify(id: String, signed: Signed?, nowMs: Long): CheckedTx? =
        if (signed != null) service.checkFirst(SignedTx(signed.id, signed.raw), nowMs) else service.checkStored(id, nowMs)

    override suspend fun broadcast(tx: CheckedTx, plan: EthSendPlan?, nowMs: Long): BroadcastResult =
        service.sendChecked(tx, nowMs, rebroadcast = plan == null, restoreTo = if (plan?.quote?.speedUp == true) TxStatus.PENDING else TxStatus.UNSEEN)
}
