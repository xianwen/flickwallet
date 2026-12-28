package app.flickwallet.data.eth

import java.math.BigInteger
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.model.Hex
import app.flickwallet.data.rpc.RpcException
import app.flickwallet.data.rpc.RpcResult

import app.flickwallet.data.json.jObj
import app.flickwallet.data.json.jStr
import app.flickwallet.data.rpc.RpcCall
import app.flickwallet.data.sync.RpcLane
data class ScannedAccount(
    val index: Int,
    val address: String,
    val balances: Map<AssetId, BigInteger>,
    val nonce: Long,
    val complete: Boolean = true,
) {
    val used: Boolean get() = nonce > 0 || balances.values.any { it.signum() > 0 }
}

class AccountScanner internal constructor(private val reads: EthReads, private val pool: RpcLane) {
    suspend fun scan(addresses: List<String>): List<ScannedAccount> {
        val net = reads.net
        val sub = addresses.flatMap { a ->
            listOf(Call3(EthNetwork.MULTICALL3, Abi.call(Abi.GET_ETH_BALANCE, Abi.addressWord(a)))) +
                net.tokens.map { t -> Call3(net.tokenContract(t)!!, Abi.call(Abi.BALANCE_OF, Abi.addressWord(a))) }
        }
        val multicall = RpcCall(
            "eth_call",
            listOf(
                jObj(
                    "to" to jStr(EthNetwork.MULTICALL3),
                    "data" to jStr(Hex.encode(Multicall3.encode(sub))),
                ),
                jStr("latest"),
            ),
        )
        val results = pool.batch(listOf(multicall) + addresses.map { reads.nonceCall(it, "latest") })
        val decoded = Multicall3.decode(Hex.decode((results[0] as? RpcResult.Ok)?.value?.string ?: throw RpcException.AllFailed(null)))
        val per = 1 + net.tokens.size
        return addresses.mapIndexed { i, a ->
            val r = decoded.subList(i * per, i * per + per)
            fun u(x: Result3) = if (x.success && x.returnData.size >= 32) Abi.uint(x.returnData, 0) else BigInteger.ZERO
            val balances = buildMap {
                put(AssetId.ETH, u(r[0]))
                net.tokens.forEachIndexed { k, t -> put(t, u(r[1 + k])) }
            }
            val nonce = (results[1 + i] as? RpcResult.Ok)?.value?.stringOrNull?.let(Hex::quantityLong)
                ?: throw RpcException.AllFailed(null)
            ScannedAccount(i, a, balances, nonce, complete = r.all { it.success && it.returnData.size >= 32 })
        }
    }
}
