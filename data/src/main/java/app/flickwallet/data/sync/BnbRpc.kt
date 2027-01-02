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

internal class BnbRpc(
    transport: HttpTransport,
    endpoints: List<EndpointConfig> = defaults,
    clock: app.flickwallet.data.rpc.Clock = app.flickwallet.data.rpc.Clock.System,
) : RpcLane, FinalityRpc {
    override suspend fun <T : Any> confirm(call: RpcCall, decode: (String, Result<RpcResult>) -> T?) =
        checked().routes.confirm(call, decode)

    private val pool = JsonRpcPool(Rules, endpoints, transport, clock)
    private val identity = EthRpcRules.chainIdentity(BnbNetwork.CHAIN_ID)

    private suspend fun checked(): JsonRpcPool {
        if (pool.states.any { !it.chainChecked }) pool.checkIdentity(identity)
        return pool
    }

    override suspend fun batch(calls: List<RpcCall>) = checked().batch(calls)

    suspend fun window(blocks: Long, logs: List<RpcCall>): List<List<RpcResult>>? {
        val pool = checked()
        val usable = pool.ranked()
        if (usable.isEmpty()) throw app.flickwallet.data.rpc.RpcException.AllBackingOff(pool.nextTryAtMs())
        val fits = usable.filter { it.config.logsRange >= blocks && group(it.config) >= CHECKS + 1 }
        val cost = { c: EndpointConfig -> requests(c, logs).sumOf { it.size } }
        val peer = fits.firstOrNull { it.bucket.available() >= cost(it.config) } ?: fits.firstOrNull() ?: return null
        return requests(peer.config, logs).map { pool.routes.pinned(peer, it, 0.0) }
    }

    private fun group(c: EndpointConfig) = minOf(c.maxBatch, c.burst)

    private fun requests(c: EndpointConfig, logs: List<RpcCall>): List<List<RpcCall>> {
        val checks = listOf(RpcCall("eth_chainId"), RpcCall("eth_blockNumber"))
        val each = group(c) - CHECKS
        return logs.chunked(if (each >= logs.size) logs.size else 1).map { checks + it }
    }

    fun widest(): Long = pool.ranked().maxOfOrNull { it.config.logsRange } ?: pool.states.minOf { it.config.logsRange }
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
        private const val CHECKS = 2

        val defaults = listOf(
            EndpointConfig("bnb-bsc-rpc.publicnode.com", "https://bsc-rpc.publicnode.com", null, EndpointKind.DEFAULT, 10, 5_000, 2.0, 10),
            EndpointConfig("bnb-bsc.drpc.org", "https://bsc.drpc.org", null, EndpointKind.DEFAULT, 3, 100, 2.0, 10),
        )
    }
}
