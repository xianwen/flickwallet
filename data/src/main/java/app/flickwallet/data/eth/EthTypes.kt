package app.flickwallet.data.eth

import java.math.BigInteger
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.model.Hex

data class Head(val number: Long, val hash: String, val parentHash: String, val timestamp: Long)

data class TransferEvent(
    val token: String,
    val from: String,
    val to: String,
    val amount: BigInteger,
    val txHash: String,
    val logIndex: Long,
    val blockNumber: Long,
    val blockHash: String,
    val removed: Boolean,
    val blockTime: Long? = null,
)

data class Receipt(val txHash: String, val blockNumber: Long, val blockHash: String, val success: Boolean, val gasUsed: BigInteger, val effectiveGasPrice: BigInteger) {
    val fee: BigInteger get() = gasUsed * effectiveGasPrice
}

data class PriceReading(val answer: BigInteger, val updatedAtSec: Long)

data class Reading(
    val ethWei: BigInteger?,
    val tokenUnits: Map<String, BigInteger?>,
    val price: PriceReading?,
    val blockNumber: Long?,
)

object EthParse {
    fun head(v: JsonValue): Head = Head(
        number = Hex.quantityLong(v["number"].string),
        hash = v["hash"].string,
        parentHash = v["parentHash"].string,
        timestamp = Hex.quantityLong(v["timestamp"].string),
    )

    fun transfer(v: JsonValue): TransferEvent? {
        val topics = v["topics"].arr.map { it.string }
        if (topics.size != 3 || !topics[0].equals(Abi.TRANSFER_TOPIC, ignoreCase = true)) return null
        val data = Hex.decode(v["data"].string)
        if (data.size != 32) return null
        return TransferEvent(
            token = v["address"].string,
            from = Abi.address(Hex.decode(topics[1])),
            to = Abi.address(Hex.decode(topics[2])),
            amount = BigInteger(1, data),
            txHash = v["transactionHash"].string,
            logIndex = Hex.quantityLong(v["logIndex"].string),
            blockNumber = Hex.quantityLong(v["blockNumber"].string),
            blockHash = v["blockHash"].string,
            removed = (v["removed"] as? JsonValue.Bool)?.value ?: false,
            blockTime = v["blockTimestamp"].stringOrNull?.let { Hex.quantityLong(it) * 1000 },
        )
    }

    fun receipt(v: JsonValue): Receipt? {
        if (v.isNull) return null
        return Receipt(
            txHash = v["transactionHash"].string,
            blockNumber = Hex.quantityLong(v["blockNumber"].string),
            blockHash = v["blockHash"].string,
            success = v["status"].stringOrNull?.let { Hex.quantity(it) == BigInteger.ONE } ?: false,
            gasUsed = Hex.quantity(v["gasUsed"].string),
            effectiveGasPrice = v["effectiveGasPrice"].stringOrNull?.let(Hex::quantity) ?: BigInteger.ZERO,
        )
    }
}
