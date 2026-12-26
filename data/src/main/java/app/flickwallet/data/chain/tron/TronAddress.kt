package app.flickwallet.data.chain.tron

import java.math.BigInteger
import java.security.MessageDigest

object TronAddress {
    private const val ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    private val FIFTY_EIGHT = BigInteger.valueOf(58)
    private val HEX = Regex("^41[0-9a-fA-F]{40}$")
    private val BASE58 = Regex("^T[1-9A-HJ-NP-Za-km-z]{33}$")

    fun decode(base58: String): ByteArray? {
        if (!BASE58.matches(base58)) return null
        var n = BigInteger.ZERO
        for (ch in base58) n = n * FIFTY_EIGHT + BigInteger.valueOf(ALPHABET.indexOf(ch).toLong())
        val body = n.toByteArray().let { if (it.size > 25 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
        if (body.size != 25) return null
        val payload = body.copyOfRange(0, 21)
        if (payload[0] != 0x41.toByte()) return null
        if (!checksum(payload).contentEquals(body.copyOfRange(21, 25))) return null
        return payload
    }

    fun encode(payload: ByteArray): String {
        require(payload.size == 21 && payload[0] == 0x41.toByte()) { "not a Tron address" }
        var n = BigInteger(1, payload + checksum(payload))
        val sb = StringBuilder()
        while (n.signum() > 0) {
            val (q, r) = n.divideAndRemainder(FIFTY_EIGHT)
            sb.append(ALPHABET[r.toInt()])
            n = q
        }
        return sb.reverse().toString()
    }

    fun normalize(s: String): String? = when {
        BASE58.matches(s) -> s.takeIf { decode(it) != null }
        HEX.matches(s) -> encode(s.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        else -> null
    }

    fun abiWord(base58: String): String {
        val b = requireNotNull(decode(base58)) { "not a Tron address" }
        return "0".repeat(24) + b.copyOfRange(1, 21).joinToString("") { "%02x".format(it) }
    }

    private fun checksum(payload: ByteArray): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256")
        return sha.digest(sha.digest(payload)).copyOfRange(0, 4)
    }
}
