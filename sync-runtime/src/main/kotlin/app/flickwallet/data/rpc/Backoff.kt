package app.flickwallet.data.rpc

import kotlin.random.Random

class Backoff(private val stepsMs: LongArray, private val jitter: Double = 0.0, private val random: Random = Random.Default) {
    var attempt = 0
        private set

    fun next(): Long {
        val base = stepsMs[minOf(attempt, stepsMs.size - 1)]
        attempt++
        if (jitter == 0.0) return base
        val spread = (random.nextDouble() * 2 - 1) * jitter
        return (base * (1 + spread)).toLong()
    }

    fun reset() {
        attempt = 0
    }

    companion object {
        fun rateLimit(random: Random = Random.Default) = Backoff(longArrayOf(2_000, 4_000, 8_000, 16_000, 32_000, 60_000), jitter = 0.2, random = random)

        fun serverError(random: Random = Random.Default) = Backoff(longArrayOf(1_000, 2_000, 4_000, 8_000, 16_000, 30_000), jitter = 0.2, random = random)
        fun reconnect(random: Random = Random.Default) =
            Backoff(longArrayOf(1_000, 2_000, 4_000, 8_000, 16_000, 32_000, 60_000), jitter = 0.2, random = random)
    }
}
