package app.flickwallet.data.eth

import java.math.BigInteger
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.json.jArr
import app.flickwallet.data.json.jBool
import app.flickwallet.data.json.jObj
import app.flickwallet.data.json.jStr
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.model.Hex
import app.flickwallet.data.rpc.RpcCall

import app.flickwallet.data.rpc.RpcException
class EthReads(override val net: EthNetwork) : EvmSendReads(net) {

    fun readAllCall(account: String, withBlockNumber: Boolean, blockTag: String = "latest"): RpcCall =
        readAllCall(listOf(account), withBlockNumber, blockTag)

    fun readAllCall(accounts: List<String>, withBlockNumber: Boolean, blockTag: String = "latest"): RpcCall {
        require(accounts.isNotEmpty())
        val calls = buildList {
            accounts.forEach { account ->
                add(Call3(EthNetwork.MULTICALL3, Abi.call(Abi.GET_ETH_BALANCE, Abi.addressWord(account))))
                net.tokens.forEach { add(Call3(net.tokenContract(it)!!, Abi.call(Abi.BALANCE_OF, Abi.addressWord(account)))) }
            }
            add(Call3(net.ethUsdFeed, Abi.LATEST_ROUND_DATA))
            if (withBlockNumber) add(Call3(EthNetwork.MULTICALL3, Abi.GET_BLOCK_NUMBER))
        }
        return EvmReads.ethCall(EthNetwork.MULTICALL3, Multicall3.encode(calls), blockTag)
    }

    fun parseReadAll(result: JsonValue, withBlockNumber: Boolean): Reading = parseReadAll(result, 1, withBlockNumber).single()

    fun parseReadAll(result: JsonValue, count: Int, withBlockNumber: Boolean): List<Reading> {
        val r = try {
            Multicall3.decode(Hex.decode(result.string))
        } catch (e: RpcException) {
            throw e
        } catch (e: Exception) {
            throw RpcException.Malformed(e)
        }
        if (r.size < count * (1 + net.tokens.size) + 1 + (if (withBlockNumber) 1 else 0)) {
            throw RpcException.Malformed(IllegalStateException("aggregate3: ${r.size} results"))
        }
        var i = 0
        val balances = List(count) {
            val eth = r[i++].uintOrNull()
            val tokens = net.tokens.associate { net.tokenContract(it)!! to r[i++].uintOrNull() }
            eth to tokens
        }
        val priceRes = r[i++]
        val price = if (priceRes.success && priceRes.returnData.size >= 160) {
            PriceReading(Abi.int(priceRes.returnData, 1), Abi.uint(priceRes.returnData, 3).toLong())
        } else {
            null
        }
        val block = if (withBlockNumber) r[i].uintOrNull()?.toLong() else null
        return balances.map { (eth, tokens) -> Reading(eth, tokens, price, block) }
    }

    fun feedCall(feed: String): RpcCall = EvmReads.ethCall(feed, Abi.LATEST_ROUND_DATA, "latest")

    fun parseFeed(result: JsonValue): PriceReading? {
        val b = runCatching { Hex.decode(result.string) }.getOrNull() ?: return null
        return if (b.size >= 160) PriceReading(Abi.int(b, 1), Abi.uint(b, 3).toLong()) else null
    }

    fun transferFilters(account: String) = EvmReads.transferFilters(account, net.tokens.map { net.tokenContract(it)!! })

    fun logsCall(filter: JsonValue, fromBlock: Long, toBlock: Long) = EvmReads.logsCall(filter, fromBlock, toBlock)

    fun logsSinceCall(filter: JsonValue, fromBlock: Long): RpcCall {
        val f = LinkedHashMap(filter.obj)
        f["fromBlock"] = jStr(Hex.quantity(fromBlock))
        return RpcCall("eth_getLogs", listOf(JsonValue.Obj(f)))
    }

    private fun Result3.uintOrNull(): BigInteger? = if (success && returnData.size >= 32) Abi.uint(returnData, 0) else null
}

internal object EvmReads {
    fun transferFilters(account: String, contracts: List<String>): List<JsonValue> {
        val tokens = JsonValue.Arr(contracts.map { jStr(it) })
        val me = jStr(Abi.addressTopic(account))
        return listOf(
            jObj("address" to tokens, "topics" to jArr(jStr(Abi.TRANSFER_TOPIC), me)),
            jObj("address" to tokens, "topics" to jArr(jStr(Abi.TRANSFER_TOPIC), JsonValue.Null, me)),
        )
    }

    fun logsCall(filter: JsonValue, fromBlock: Long, toBlock: Long): RpcCall {
        val f = LinkedHashMap(filter.obj)
        f["fromBlock"] = jStr(Hex.quantity(fromBlock))
        f["toBlock"] = jStr(Hex.quantity(toBlock))
        return RpcCall("eth_getLogs", listOf(JsonValue.Obj(f)))
    }

    fun ethCall(to: String, data: ByteArray, blockTag: String) =
        RpcCall("eth_call", listOf(jObj("to" to jStr(to), "data" to jStr(Hex.encode(data))), jStr(blockTag)))
}


open class EvmSendReads(open val net: app.flickwallet.data.model.EvmNetwork) {
    fun ethBalanceCall(account: String, blockTag: String = "latest"): RpcCall =
        EvmReads.ethCall(EthNetwork.MULTICALL3, Abi.call(Abi.GET_ETH_BALANCE, Abi.addressWord(account)), blockTag)

    fun parseUint(result: JsonValue): BigInteger {
        val bytes = runCatching { Hex.decode(result.string) }.getOrElse { throw RpcException.Malformed(it) }
        if (bytes.size != 32) throw RpcException.Malformed(IllegalStateException("eth_call answered ${bytes.size} bytes"))
        return BigInteger(1, bytes)
    }

    fun receiptCall(hash: String) = RpcCall("eth_getTransactionReceipt", listOf(jStr(hash)))

    fun finalizedCall() = RpcCall("eth_getBlockByNumber", listOf(jStr("finalized"), jBool(false)))

    fun blockCall(number: Long) = RpcCall("eth_getBlockByNumber", listOf(jStr(Hex.quantity(number)), jBool(false)))

    fun blockNumberCall() = RpcCall("eth_blockNumber")

    fun chainIdCall() = RpcCall("eth_chainId")

    fun nonceCall(account: String, tag: String = "pending") = RpcCall("eth_getTransactionCount", listOf(jStr(account), jStr(tag)))

    fun transactionCall(hash: String) = RpcCall("eth_getTransactionByHash", listOf(jStr(hash)))

    fun codeCall(address: String) = RpcCall("eth_getCode", listOf(jStr(address), jStr("latest")))

    fun feeHistoryCall() = RpcCall(
        "eth_feeHistory",
        listOf(jStr("0xa"), jStr("latest"), JsonValue.Arr(listOf(JsonValue.Num("25"), JsonValue.Num("50"), JsonValue.Num("75")))),
    )

    fun estimateGasCall(from: String, to: String, valueWei: BigInteger, data: ByteArray) = RpcCall(
        "eth_estimateGas",
        listOf(jObj("from" to jStr(from), "to" to jStr(to), "value" to jStr(Hex.quantity(valueWei)), "data" to jStr(Hex.encode(data)))),
    )
}
