package app.flickwallet.sync.provider

import app.flickwallet.time.Clock

abstract class HeightWindow(
    private val maxAhead: Long,
    private val blockMs: Long,
    @get:JvmSynthetic internal val clock: Clock,
    private val elapsedGrowth: Boolean,
) {
    private fun time() = if (elapsedGrowth) clock.elapsedMs() else clock.nowMs()
    private class Best(val height: Long, val atMs: Long)
    @Volatile private var best: Best? = null
    val bestHeight get() = best?.height
    @Volatile var generation = 0L
        private set

    @Synchronized fun seed(height: Long, atMs: Long) {
        if (best == null) best = Best(height, if (elapsedGrowth) time() - (clock.nowMs() - atMs).coerceAtLeast(0) else atMs)
    }

    fun limit(): Long? = best?.let { b ->
        val since = (time() - b.atMs).coerceIn(0, Long.MAX_VALUE / 2)
        b.height + maxAhead + 2 * since / blockMs
    }

    @Synchronized protected fun advance(height: Long, acceptAll: Boolean): Boolean {
        val max = limit()
        if (!acceptAll && max != null && height > max) return false
        val b = best
        if (b == null || height >= b.height) best = Best(height, time())
        return true
    }

    @JvmSynthetic @Synchronized internal fun rebase(from: Long, height: Long, validThroughElapsedMs: Long) {
        if (clock.elapsedMs() > validThroughElapsedMs) return
        val current = best?.height ?: return
        generation++
        if (current == from || current - height > maxAhead) best = Best(height, time())
    }
}
