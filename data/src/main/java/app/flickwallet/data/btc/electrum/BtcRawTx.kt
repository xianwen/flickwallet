package app.flickwallet.data.btc.electrum

data class RawTxIn(val prevTxid: String, val vout: Long, val coinbase: Boolean)

class RawTxOut(val valueSat: Long, val script: ByteArray)

class RawTx(val txid: String, val inputs: List<RawTxIn>, val outputs: List<RawTxOut>) {
    val coinbase: Boolean get() = inputs.size == 1 && inputs[0].coinbase

    companion object {
        private const val MAX_COUNT = 100_000
        private const val MAX_SCRIPT = 10_000
        private const val MAX_WITNESS_ITEM = 4_000_000
        private const val MAX_TX_BYTES = 4_000_000

        fun parse(hex: String): RawTx {
            require(hex.length <= MAX_TX_BYTES * 2) { "transaction too large" }
            val b = hexToBytes(hex)
            val r = ByteReader(b)
            r.skip(4)
            var segwit = false
            if (r.remaining() >= 2 && b[r.pos] == 0.toByte() && b[r.pos + 1] == 1.toByte()) {
                segwit = true
                r.skip(2)
            }
            val insStart = r.pos
            val nIn = r.count(MAX_COUNT)
            require(nIn > 0) { "no inputs" }
            val inputs = ArrayList<RawTxIn>(nIn)
            repeat(nIn) {
                val prev = r.bytes(32)
                val vout = r.u32()
                r.bytes(r.count(MAX_SCRIPT))
                r.skip(4)
                val coinbase = prev.all { it == 0.toByte() } && vout == 0xffffffffL
                inputs += RawTxIn(prev.reversedArray().toHex(), vout, coinbase)
            }
            val nOut = r.count(MAX_COUNT)
            val outputs = ArrayList<RawTxOut>(nOut)
            repeat(nOut) {
                val value = r.i64()
                require(value in 0..2_100_000_000_000_000L) { "bad output value" }
                outputs += RawTxOut(value, r.bytes(r.count(MAX_SCRIPT)))
            }
            val outsEnd = r.pos
            if (segwit) {
                repeat(nIn) {
                    val items = r.count(MAX_COUNT)
                    repeat(items) { r.skip(r.count(MAX_WITNESS_ITEM)) }
                }
            }
            val lockStart = r.pos
            r.skip(4)
            require(r.remaining() == 0) { "trailing bytes" }
            val stripped = if (segwit) {
                b.copyOfRange(0, 4) + b.copyOfRange(insStart, outsEnd) + b.copyOfRange(lockStart, lockStart + 4)
            } else b
            return RawTx(sha256(sha256(stripped)).reversedArray().toHex(), inputs, outputs)
        }
    }
}

data class BlockHeader(val hash: String, val timeSec: Long, val prevHash: String) {
    companion object {
        fun parse(hex: String): BlockHeader {
            require(hex.length == 160) { "a header is 80 bytes" }
            val b = hexToBytes(hex)
            val r = ByteReader(b)
            r.skip(4)
            val prev = r.bytes(32).reversedArray().toHex()
            r.skip(32)
            val time = r.u32()
            return BlockHeader(sha256(sha256(b)).reversedArray().toHex(), time, prev)
        }
    }
}

internal class ByteReader(private val b: ByteArray) {
    var pos = 0
        private set

    fun remaining() = b.size - pos

    private fun need(n: Int) {
        require(n >= 0 && n <= remaining()) { "truncated" }
    }

    fun skip(n: Int) {
        need(n)
        pos += n
    }

    fun bytes(n: Int): ByteArray {
        need(n)
        return b.copyOfRange(pos, pos + n).also { pos += n }
    }

    fun u8(): Int {
        need(1)
        return b[pos++].toInt() and 0xff
    }

    fun u32(): Long {
        need(4)
        var v = 0L
        for (i in 0 until 4) v = v or ((b[pos + i].toLong() and 0xff) shl (8 * i))
        pos += 4
        return v
    }

    fun i64(): Long {
        need(8)
        var v = 0L
        for (i in 0 until 8) v = v or ((b[pos + i].toLong() and 0xff) shl (8 * i))
        pos += 8
        return v
    }

    fun count(max: Int): Int {
        val first = u8()
        val v: Long = when (first) {
            0xfd -> (u8() or (u8() shl 8)).toLong()
            0xfe -> u32()
            0xff -> i64()
            else -> first.toLong()
        }
        require(v in 0..max.toLong()) { "count too large" }
        return v.toInt()
    }
}
