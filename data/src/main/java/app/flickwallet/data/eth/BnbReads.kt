package app.flickwallet.data.eth

import app.flickwallet.core.Network
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.json.jStr
import app.flickwallet.data.model.BnbAsset
import app.flickwallet.data.model.BnbNetwork
import app.flickwallet.data.model.Hex
import app.flickwallet.data.rpc.RpcCall
import app.flickwallet.data.rpc.RpcException
import app.flickwallet.data.rpc.RpcResult
import app.flickwallet.data.rpc.valueOrThrow
import app.flickwallet.data.rpc.isArchiveRefused
import app.flickwallet.data.rpc.isRangeLimit
import java.math.BigInteger
import kotlinx.coroutines.CancellationException

class BnbReads(
    network: Network,
    private val account: String,
    private val window: (suspend (Long, List<RpcCall>) -> List<List<RpcResult>>?)? = null,
    private val batch: suspend (List<RpcCall>) -> List<RpcResult>,
) {
    init {
        require(network == Network.MAINNET)
        Abi.addressWord(account)
    }

    private suspend fun read(calls: List<RpcCall>): List<JsonValue> {
        val replies = batch(listOf(RpcCall("eth_chainId")) + calls)
        require(replies.size == calls.size + 1)
        require(Hex.quantityLong(replies.first().valueOrThrow().string) == BnbNetwork.CHAIN_ID)
        return replies.drop(1).map { it.valueOrThrow() }
    }

    suspend fun head(): Long {
        val hex = read(listOf(RpcCall("eth_blockNumber"))).single().string
        require(hex.startsWith("0x") && hex.length > 2 && hex.drop(2).all { it in HEX })
        return Hex.quantityLong(hex)
    }

    suspend fun balances(block: Long): Map<BnbAsset, BigInteger> {
        require(block >= 0)
        val tag = Hex.quantity(block)
        val data = Abi.call(Abi.BALANCE_OF, Abi.addressWord(account))
        val calls = BnbAsset.entries.map { asset ->
            asset.contract?.let { EvmReads.ethCall(it, data, tag) }
                ?: RpcCall("eth_getBalance", listOf(jStr(account), jStr(tag)))
        }
        return BnbAsset.entries.zip(read(calls)).associate { (asset, value) ->
            val hex = value.string
            require(hex.startsWith("0x") && hex.length in 3..66 && hex.drop(2).all { it in HEX })
            if (asset.contract != null) require(hex.length == 66)
            asset to Hex.quantity(hex)
        }
    }

    suspend fun activity(blocks: LongRange): BnbWindow {
        require(!blocks.isEmpty() && blocks.first >= 0)
        val filters = EvmReads.transferFilters(account, BnbNetwork.tokens.map { checkNotNull(it.contract) })
        val logs = filters.map { EvmReads.logsCall(it, blocks.first, blocks.last) }
        val span = blocks.last - blocks.first + 1
        return try {
            val groups = if (window == null) listOf(batch(listOf(RpcCall("eth_chainId"), RpcCall("eth_blockNumber")) + logs))
                else window.invoke(span, logs) ?: return BnbWindow.TooWide(blocks)
            val errors = groups.flatten().filterIsInstance<RpcResult.Err>()
            if (errors.any { it.isArchiveRefused }) return BnbWindow.Beyond(blocks)
            if (errors.any { it.isRangeLimit }) return BnbWindow.TooWide(blocks)
            require(groups.sumOf { it.size - 2 } == logs.size)
            val pages = groups.flatMap { replies ->
                require(replies.size >= 3)
                require(Hex.quantityLong(replies[0].valueOrThrow().string) == BnbNetwork.CHAIN_ID)
                require(Hex.quantityLong(replies[1].valueOrThrow().string) >= blocks.last)
                replies.drop(2).map { it.valueOrThrow() }
            }
            val events = linkedMapOf<Pair<String, Long>, TransferEvent>()
            pages.forEachIndexed { index, page ->
                for (log in page.arr) {
                    val event = requireNotNull(EthParse.transfer(log))
                    require(!event.removed && event.blockNumber in blocks && event.logIndex >= 0)
                    require((if (index == 0) event.from else event.to).equals(account, ignoreCase = true))
                    require(BnbNetwork.asset(Network.MAINNET, BnbNetwork.CHAIN_ID, event.token) != null)
                    require(event.txHash.startsWith("0x") && Hex.decode(event.txHash).size == 32)
                    require(event.blockHash.startsWith("0x") && Hex.decode(event.blockHash).size == 32)
                    require(log["removed"].isNull || log["removed"] is JsonValue.Bool)
                    require(listOf("logIndex", "blockNumber").all { field ->
                        val value = log[field].string
                        value.startsWith("0x") && value.length > 2 && value.drop(2).all { it in HEX }
                    })
                    val key = event.txHash.lowercase() to event.logIndex
                    val old = events.put(key, event)
                    require(old == null || old == event)
                }
            }
            BnbWindow.TokenLogs(blocks, withBlockTimes(events.values))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.isThrottle) throw e
            if (e !is RpcException && e !is IllegalArgumentException &&
                e !is app.flickwallet.data.json.JsonShapeException && e !is ArithmeticException) throw e
            BnbWindow.Gap(blocks)
        }
    }

    private suspend fun withBlockTimes(events: Collection<TransferEvent>): List<TransferEvent> {
        val missing = events.filter { it.blockTime == null }.map { it.blockNumber }.distinct()
        val headers = mutableMapOf<Long, Pair<String, Long>>()
        for (chunk in missing.chunked(9)) {
            val calls = chunk.map { height -> EvmSendReads(BnbNetwork).blockCall(height) }
            chunk.zip(read(calls)).forEach { (height, header) ->
                require(Hex.quantityLong(header["number"].string) == height)
                val seconds = Hex.quantityLong(header["timestamp"].string)
                require(seconds > 0)
                headers[height] = header["hash"].string to Math.multiplyExact(seconds, 1000L)
            }
        }
        return events.map { event ->
            val header = headers[event.blockNumber] ?: return@map event
            require(header.first.equals(event.blockHash, true))
            event.copy(blockTime = header.second)
        }
    }

    private companion object {
        const val HEX = "0123456789abcdefABCDEF"
    }
}

val Throwable.isThrottle: Boolean get() = this is RpcException.AllBackingOff || this is RpcException.WindowFull ||
    this is RpcException.RateLimited || (this is RpcException.AllFailed && last is RpcException.RateLimited)

sealed interface BnbWindow {
    val blocks: LongRange
    data class Gap(override val blocks: LongRange) : BnbWindow
    data class TooWide(override val blocks: LongRange) : BnbWindow
    data class Beyond(override val blocks: LongRange) : BnbWindow
    data class TokenLogs(override val blocks: LongRange, val events: List<TransferEvent>) : BnbWindow
}
