package app.flickwallet.data.rpc

class TokenBucket(private val ratePerSecond: Double, val burst: Int, private val clock: Clock) {
    private var tokens = burst.toDouble()
    private var lastMs = clock.monoMs()

    @Synchronized
    fun tryTake(n: Int = 1): Boolean {
        refill()
        val need = minOf(n.toDouble(), burst.toDouble())
        if (tokens + 1e-9 < need) return false
        tokens -= need
        return true
    }

    @Synchronized
    fun waitMs(n: Int = 1): Long {
        refill()
        val missing = minOf(n.toDouble(), burst.toDouble()) - tokens
        return if (missing <= 0) 0 else kotlin.math.ceil(missing / ratePerSecond * 1000).toLong()
    }

    @Synchronized
    fun drain() {
        refill()
        tokens = 0.0
    }

    @Synchronized
    fun available(): Double {
        refill()
        return tokens
    }

    private fun refill() {
        val now = clock.monoMs()
        tokens = minOf(burst.toDouble(), tokens + (now - lastMs) / 1000.0 * ratePerSecond)
        lastMs = now
    }
}
