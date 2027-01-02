package app.flickwallet.data.rpc

import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.json.jStr
import app.flickwallet.data.model.EndpointConfig
import app.flickwallet.data.model.Hex
import app.flickwallet.data.send.CheckedTx

import app.flickwallet.core.ChainKind
import app.flickwallet.core.FlickCore
import app.flickwallet.data.live.DropRules
import app.flickwallet.data.net.ResumeGrace
class EndpointPool(
    endpoints: List<EndpointConfig>,
    transport: HttpTransport,
    clock: Clock = Clock.System,
    readTimeoutMs: Long = 6_000,
    broadcastTimeoutMs: Long = 10_000,
    random: kotlin.random.Random = kotlin.random.Random.Default,
    grace: ResumeGrace = ResumeGrace.shared,
) : JsonRpcPool(EthRpcRules, endpoints, transport, clock, readTimeoutMs, broadcastTimeoutMs, random, grace) {

    suspend fun checkChains(expected: Long) = checkIdentity(EthRpcRules.chainIdentity(expected))

    companion object {
        const val BLOCK_MS = 12_000L

        const val MAX_AHEAD_BLOCKS = 10_000L
    }
}

object EthRpcRules : JsonRpcRules {
    override val chain get() = ChainKind.ETH
    override val blockMs: Long get() = EndpointPool.BLOCK_MS
    override val maxAheadBlocks: Long get() = EndpointPool.MAX_AHEAD_BLOCKS

    fun chainIdentity(expected: Long) = RpcIdentity(RpcCall("eth_chainId")) { v ->
        v.stringOrNull?.let { runCatching { Hex.quantityLong(it) }.getOrNull() }?.let { it == expected }
    }

    override fun isRateLimit(e: RpcResult.Err) = e.isRateLimit

    override fun failsOver(e: RpcResult.Err) = e.isBlockUnavailable

    override fun refusesQuery(e: RpcResult.Err) = e.isRangeLimit || e.isArchiveRefused

    override fun broadcastCall(tx: CheckedTx) = RpcCall("eth_sendRawTransaction", listOf(jStr(Hex.encode(tx.raw))))

    override fun txId(tx: CheckedTx): String = Hex.encode(FlickCore.keccak256(tx.raw))

    override fun accepts(result: JsonValue, txId: String) = result.stringOrNull.equals(txId, ignoreCase = true)

    override fun provesNothing(e: RpcResult.Err) = DropRules.isKnownMessage(e.message)
}

val RpcResult.Err.isRateLimit: Boolean
    get() = (code == -32005L && !isRangeLimit) || code == 429L ||
        message.contains("rate limit", ignoreCase = true) || message.contains("too many requests", ignoreCase = true)

val RpcResult.Err.isRangeLimit: Boolean
    get() = listOf("block range", "max range", "range limit", "more than", "results", "ranges over").any { message.contains(it, ignoreCase = true) } && !isBatchTooLarge

val RpcResult.Err.isArchiveRefused: Boolean
    get() = message.contains("archive", ignoreCase = true) && message.contains("token", ignoreCase = true)

val RpcResult.Err.isBlockUnavailable: Boolean
    get() = listOf("header not found", "unknown block", "block not found", "missing trie node").any {
        message.contains(it, ignoreCase = true)
    }

val RpcResult.Err.isBatchTooLarge: Boolean get() = message.contains("batch", ignoreCase = true) && message.contains("not allowed", ignoreCase = true)
