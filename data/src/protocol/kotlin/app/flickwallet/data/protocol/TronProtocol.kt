package app.flickwallet.data.protocol

import java.math.BigInteger

object TronProtocol {
    private const val MAX_HEIGHT = Long.MAX_VALUE / 4

    fun sane(height: Long, time: Long) = height in 0..MAX_HEIGHT && time in 1..Long.MAX_VALUE / 4

    fun validHeader(number: Long, id: String, time: Long, now: Long) =
        sane(number, time) && id.length == 64 && id.take(16).toLongOrNull(16) == number && time <= now + TronProfile.FUTURE_MS

    fun remainingMs(time: Long, now: Long) = TronProfile.bounds.maxAgeMs - (now - time)

    fun near(previous: Long, number: Long) = previous - number <= TronProfile.RETAIN_BLOCKS

    fun pastExpiry(solidTime: Long, expiration: Long) = solidTime - TronProfile.EXPIRY_MARGIN_MS > expiration

    fun window(maxValidityMs: Long) = minOf(TronProfile.VALIDITY_MS, maxValidityMs)

    fun tokenTransfer(contract: String?, token: String, data: String?, toWord: String?, amount: BigInteger) =
        toWord != null && contract == token && data == "a9059cbb" + toWord + "%064x".format(amount)

    const val NATIVE_STREAM = "trx"
    const val TOKEN_STREAM = "usdt_tron"
    const val META_PREFIX = "hist_tron_"
    const val DONE = "done"

    fun pageKey(stream: String) = META_PREFIX + stream
    fun nextFingerprint(next: String?) = next ?: DONE
}

class StoredPlan(
    val network: String, val from: String, val to: String, val amount: Long, val token: String?,
    val feeLimitSun: Long, val refBlockNum: Long, val refBlockId: String, val timestampMs: Long, val expirationMs: Long,
) {
    fun encode() = listOf("2", network, from, to, amount, token ?: "-", feeLimitSun, refBlockNum, refBlockId,
        timestampMs, expirationMs).joinToString("|")

    companion object {
        fun decode(text: String): StoredPlan? = try {
            val f = text.split("|")
            if (f.size != 11 || f[0] != "2") null else StoredPlan(f[1], f[2], f[3], f[4].toLong(), f[5].takeIf { it != "-" },
                f[6].toLong(), f[7].toLong(), f[8], f[9].toLong(), f[10].toLong())
        } catch (_: NumberFormatException) {
            null
        }
    }
}
