package app.flickwallet.data.model

import java.math.BigInteger

object Hex {
    private val DIGITS = "0123456789abcdef".toCharArray()

    fun encode(bytes: ByteArray): String {
        val out = CharArray(2 + bytes.size * 2)
        out[0] = '0'
        out[1] = 'x'
        bytes.forEachIndexed { i, b ->
            out[2 + 2 * i] = DIGITS[(b.toInt() shr 4) and 0xf]
            out[3 + 2 * i] = DIGITS[b.toInt() and 0xf]
        }
        return String(out)
    }

    fun decode(hex: String): ByteArray {
        val s = hex.removePrefix("0x").removePrefix("0X")
        require(s.length % 2 == 0) { "odd hex length" }
        return ByteArray(s.length / 2) { i -> ((digit(s[2 * i]) shl 4) or digit(s[2 * i + 1])).toByte() }
    }

    fun quantity(hex: String): BigInteger {
        val s = hex.removePrefix("0x")
        return if (s.isEmpty()) BigInteger.ZERO else BigInteger(s, 16)
    }

    fun quantityLong(hex: String): Long = quantity(hex).longValueExact()

    fun quantity(value: Long): String = "0x" + java.lang.Long.toHexString(value)

    fun quantity(value: BigInteger): String = "0x" + value.toString(16)

    private fun digit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> throw IllegalArgumentException("not hex")
    }
}
