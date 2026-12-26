package app.flickwallet.data.eth

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import app.flickwallet.data.model.Hex

object Abi {
    val GET_ETH_BALANCE = Hex.decode("0x4d2301cc")
    val GET_BLOCK_NUMBER = Hex.decode("0x42cbb15c")
    val BALANCE_OF = Hex.decode("0x70a08231")
    val LATEST_ROUND_DATA = Hex.decode("0xfeaf968c")
    val AGGREGATE3 = Hex.decode("0x82ad56cb")
    const val TRANSFER_TOPIC = "0xddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef"

    fun word(v: BigInteger): ByteArray {
        require(v.signum() >= 0)
        val b = v.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else it }
        return ByteArray(32 - b.size) + b
    }

    fun word(v: Long): ByteArray = word(BigInteger.valueOf(v))

    fun addressWord(address: String): ByteArray {
        val a = Hex.decode(address)
        require(a.size == 20) { "not an address" }
        return ByteArray(12) + a
    }

    fun addressTopic(address: String): String = Hex.encode(addressWord(address))

    fun call(selector: ByteArray, vararg words: ByteArray): ByteArray =
        ByteArrayOutputStream().apply {
            write(selector)
            words.forEach { write(it) }
        }.toByteArray()

    fun uint(data: ByteArray, wordIndex: Int): BigInteger = BigInteger(1, data.copyOfRange(wordIndex * 32, wordIndex * 32 + 32))

    fun int(data: ByteArray, wordIndex: Int): BigInteger = BigInteger(data.copyOfRange(wordIndex * 32, wordIndex * 32 + 32))

    fun address(word: ByteArray): String {
        require(word.size == 32 && word.take(12).all { it == 0.toByte() }) { "not an address word" }
        return Hex.encode(word.copyOfRange(12, 32))
    }
}

class Call3(val target: String, val callData: ByteArray, val allowFailure: Boolean = true)

class Result3(val success: Boolean, val returnData: ByteArray)

object Multicall3 {
    fun encode(calls: List<Call3>): ByteArray {
        val tuples = calls.map { c ->
            val padded = (c.callData.size + 31) / 32 * 32
            Abi.addressWord(c.target) + Abi.word(if (c.allowFailure) 1L else 0L) + Abi.word(0x60L) +
                Abi.word(c.callData.size.toLong()) + c.callData + ByteArray(padded - c.callData.size)
        }
        val out = ByteArrayOutputStream()
        out.write(Abi.AGGREGATE3)
        out.write(Abi.word(0x20L))
        out.write(Abi.word(calls.size.toLong()))
        var offset = 32L * calls.size
        tuples.forEach { t ->
            out.write(Abi.word(offset))
            offset += t.size
        }
        tuples.forEach { out.write(it) }
        return out.toByteArray()
    }

    fun decode(data: ByteArray): List<Result3> {
        fun u(at: Int): Int = BigInteger(1, data.copyOfRange(at, at + 32)).intValueExact()
        val arrayStart = u(0)
        val n = u(arrayStart)
        val heads = arrayStart + 32
        require(arrayStart in 0..data.size - 32 && n <= (data.size - heads).coerceAtLeast(0) / 32) { "invalid aggregate3 result count" }
        return List(n) { i ->
            val tuple = heads + u(heads + 32 * i)
            val success = u(tuple) != 0
            val bytesAt = tuple + u(tuple + 32)
            val len = u(bytesAt)
            Result3(success, data.copyOfRange(bytesAt + 32, bytesAt + 32 + len))
        }
    }
}
