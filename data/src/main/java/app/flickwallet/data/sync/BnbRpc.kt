package app.flickwallet.data.sync

import app.flickwallet.core.ChainKind
import app.flickwallet.data.model.BnbNetwork
import app.flickwallet.data.model.EndpointConfig
import app.flickwallet.data.model.EndpointKind
import app.flickwallet.data.rpc.EthRpcRules
import app.flickwallet.data.rpc.HttpTransport
import app.flickwallet.data.rpc.JsonRpcPool
import app.flickwallet.data.rpc.JsonRpcRules
import app.flickwallet.data.rpc.RpcResult
import app.flickwallet.data.rpc.RpcCall
import app.flickwallet.data.send.CheckedTx

internal class BnbRpc(transport: HttpTransport, endpoints: List<EndpointConfig> = defaults) : RpcLane, FinalityRpc {
    override suspend fun <T : Any> confirm(call: RpcCall, decode: (String, Result<RpcResult>) -> T?) =
        checked().routes.confirm(call, decode)

    private val pool = JsonRpcPool(Rules, endpoints, transport)
    private val identity = EthRpcRules.chainIdentity(BnbNetwork.CHAIN_ID)

    private suspend fun checked(): JsonRpcPool {
        if (pool.states.any { !it.chainChecked }) pool.checkIdentity(identity)
        return pool
    }

    override suspend fun batch(calls: List<RpcCall>) = checked().batch(calls)
    override suspend fun batchEach(calls: List<RpcCall>) = checked().batchEach(calls)
    override suspend fun broadcast(tx: CheckedTx) = checked().broadcast(tx)
    override suspend fun broadcastAnswers(tx: CheckedTx) = checked().broadcastAnswers(tx)
    fun hosts() = pool.states.map { it.hostState() }
    suspend fun probe() { checked().probeEach(listOf(RpcCall("eth_blockNumber"))) }
    fun onNetworkBack() = pool.onNetworkBack()
    override fun configuredCount() = pool.configuredCount()

    private object Rules : JsonRpcRules by EthRpcRules {
        override val chain = ChainKind.BNB
        override val requireIdentityForReads = true
    }

    companion object {
        val defaults = listOf("bsc-rpc.publicnode.com", "bsc.drpc.org").map { host ->
            EndpointConfig("bnb-$host", "https://$host", null, EndpointKind.DEFAULT, 10, 100, 2.0, 10)
        }
    }
}
