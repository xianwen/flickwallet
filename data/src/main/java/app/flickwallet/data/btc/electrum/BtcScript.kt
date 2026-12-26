package app.flickwallet.data.btc.electrum

import java.math.BigInteger
import java.security.MessageDigest
import app.flickwallet.core.Network

object BtcScript {
    private const val CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private const val BECH32_CONST = 1
    private const val BECH32M_CONST = 0x2bc830a3
    private const val B58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

    private fun hrp(network: Network) = if (network == Network.MAINNET) "bc" else "tb"
    private fun p2pkhVersion(network: Network) = if (network == Network.MAINNET) 0x00 else 0x6f
    private fun p2shVersion(network: Network) = if (network == Network.MAINNET) 0x05 else 0xc4

    fun toScript(address: String, network: Network): ByteArray {
        require(address.length in 14..90) { "bad address length" }
        val lower = address.lowercase()
        if (lower.startsWith(hrp(network) + "1")) return segwitScript(address, network)
        val raw = base58CheckDecode(address)
        require(raw.size == 21) { "bad address payload" }
        val hash = raw.copyOfRange(1, 21)
        return when (raw[0].toInt() and 0xff) {
            p2pkhVersion(network) -> byteArrayOf(0x76, 0xa9.toByte(), 0x14) + hash + byteArrayOf(0x88.toByte(), 0xac.toByte())
            p2shVersion(network) -> byteArrayOf(0xa9.toByte(), 0x14) + hash + byteArrayOf(0x87.toByte())
            else -> throw IllegalArgumentException("address is for another network")
        }
    }

    fun toAddress(script: ByteArray, network: Network): String? {
        val s = script
        if (s.size == 25 && s[0] == 0x76.toByte() && s[1] == 0xa9.toByte() && s[2] == 0x14.toByte() && s[23] == 0x88.toByte() && s[24] == 0xac.toByte()) {
            return base58CheckEncode(byteArrayOf(p2pkhVersion(network).toByte()) + s.copyOfRange(3, 23))
        }
        if (s.size == 23 && s[0] == 0xa9.toByte() && s[1] == 0x14.toByte() && s[22] == 0x87.toByte()) {
            return base58CheckEncode(byteArrayOf(p2shVersion(network).toByte()) + s.copyOfRange(2, 22))
        }
        if (s.size in 4..42) {
            val op = s[0].toInt() and 0xff
            val version = when (op) {
                0x00 -> 0
                in 0x51..0x60 -> op - 0x50
                else -> return null
            }
            val len = s[1].toInt() and 0xff
            if (len !in 2..40 || s.size != len + 2) return null
            if (version == 0 && len != 20 && len != 32) return null
            return segwitAddress(hrp(network), version, s.copyOfRange(2, s.size))
        }
        return null
    }

    fun scripthash(script: ByteArray): String = sha256(script).reversedArray().toHex()

    fun scripthash(address: String, network: Network): String = scripthash(toScript(address, network))

    private fun segwitScript(address: String, network: Network): ByteArray {
        val (hrp, data, const) = bech32Decode(address)
        require(hrp == hrp(network)) { "address is for another network" }
        require(data.isNotEmpty()) { "empty segwit data" }
        val version = data[0]
        require(version in 0..16) { "bad witness version" }
        require(const == if (version == 0) BECH32_CONST else BECH32M_CONST) { "bad checksum variant" }
        val program = convertBits(data.copyOfRange(1, data.size), 5, 8, pad = false)
        require(program.size in 2..40) { "bad witness program length" }
        require(version != 0 || program.size == 20 || program.size == 32) { "bad v0 program length" }
        val op = if (version == 0) 0 else 0x50 + version
        return byteArrayOf(op.toByte(), program.size.toByte()) + program
    }

    private fun segwitAddress(hrp: String, version: Int, program: ByteArray): String {
        val data = intArrayOf(version) + convertBits(program, 8, 5, pad = true).map { it.toInt() and 0xff }.toIntArray()
        val const = if (version == 0) BECH32_CONST else BECH32M_CONST
        val checksum = createChecksum(hrp, data, const)
        return hrp + "1" + (data + checksum).joinToString("") { CHARSET[it].toString() }
    }

    private fun polymod(values: IntArray): Int {
        val gen = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)
        var chk = 1
        for (v in values) {
            val b = chk ushr 25
            chk = ((chk and 0x1ffffff) shl 5) xor v
            for (i in 0 until 5) if ((b ushr i) and 1 == 1) chk = chk xor gen[i]
        }
        return chk
    }

    private fun hrpExpand(hrp: String): IntArray =
        hrp.map { it.code ushr 5 }.toIntArray() + intArrayOf(0) + hrp.map { it.code and 31 }.toIntArray()

    private fun createChecksum(hrp: String, data: IntArray, const: Int): IntArray {
        val mod = polymod(hrpExpand(hrp) + data + IntArray(6)) xor const
        return IntArray(6) { (mod ushr (5 * (5 - it))) and 31 }
    }

    private fun bech32Decode(text: String): Triple<String, IntArray, Int> {
        require(text.all { it.code in 33..126 }) { "bad character" }
        require(text == text.lowercase() || text == text.uppercase()) { "mixed case" }
        val s = text.lowercase()
        val sep = s.lastIndexOf('1')
        require(sep >= 1 && sep + 7 <= s.length) { "bad separator" }
        val hrp = s.substring(0, sep)
        val data = IntArray(s.length - sep - 1) { i ->
            CHARSET.indexOf(s[sep + 1 + i]).also { require(it >= 0) { "bad character" } }
        }
        val const = polymod(hrpExpand(hrp) + data)
        require(const == BECH32_CONST || const == BECH32M_CONST) { "bad checksum" }
        return Triple(hrp, data.copyOfRange(0, data.size - 6), const)
    }

    private fun convertBits(data: ByteArray, from: Int, to: Int, pad: Boolean): ByteArray = convertBits(data.map { it.toInt() and 0xff }.toIntArray(), from, to, pad)

    private fun convertBits(data: IntArray, from: Int, to: Int, pad: Boolean): ByteArray {
        var acc = 0
        var bits = 0
        val out = ArrayList<Byte>()
        val maxv = (1 shl to) - 1
        for (v in data) {
            require(v ushr from == 0) { "bad value" }
            acc = (acc shl from) or v
            bits += from
            while (bits >= to) {
                bits -= to
                out += ((acc ushr bits) and maxv).toByte()
            }
        }
        if (pad) {
            if (bits > 0) out += ((acc shl (to - bits)) and maxv).toByte()
        } else {
            require(bits < from && ((acc shl (to - bits)) and maxv) == 0) { "bad padding" }
        }
        return out.toByteArray()
    }

    private fun base58CheckDecode(text: String): ByteArray {
        require(text.length <= 40) { "bad address length" }
        var n = BigInteger.ZERO
        for (c in text) {
            val d = B58.indexOf(c)
            require(d >= 0) { "bad character" }
            n = n.multiply(BigInteger.valueOf(58)).add(BigInteger.valueOf(d.toLong()))
        }
        val body = n.toByteArray().let { if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
        val zeros = text.takeWhile { it == '1' }.length
        val full = ByteArray(zeros) + (if (n.signum() == 0) ByteArray(0) else body)
        require(full.size > 4) { "too short" }
        val payload = full.copyOfRange(0, full.size - 4)
        val check = sha256(sha256(payload)).copyOfRange(0, 4)
        require(check.contentEquals(full.copyOfRange(full.size - 4, full.size))) { "bad checksum" }
        return payload
    }

    private fun base58CheckEncode(payload: ByteArray): String {
        val full = payload + sha256(sha256(payload)).copyOfRange(0, 4)
        var n = BigInteger(1, full)
        val sb = StringBuilder()
        val b58 = BigInteger.valueOf(58)
        while (n.signum() > 0) {
            val qr = n.divideAndRemainder(b58)
            sb.append(B58[qr[1].toInt()])
            n = qr[0]
        }
        for (b in full) if (b == 0.toByte()) sb.append('1') else break
        return sb.reverse().toString()
    }
}

internal fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

internal fun ByteArray.toHex(): String {
    val hex = "0123456789abcdef"
    val sb = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xff
        sb.append(hex[v ushr 4]).append(hex[v and 15])
    }
    return sb.toString()
}

internal fun hexToBytes(s: String): ByteArray {
    require(s.length % 2 == 0) { "odd hex length" }
    val out = ByteArray(s.length / 2)
    for (i in out.indices) {
        val hi = hexDigit(s[2 * i])
        val lo = hexDigit(s[2 * i + 1])
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}

private fun hexDigit(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> throw IllegalArgumentException("bad hex")
}
