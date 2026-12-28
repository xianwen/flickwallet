package app.flickwallet.screens

internal object DragReorder {
    fun <K> settle(
        order: List<K>,
        held: K,
        offset: Float,
        height: (K) -> Int,
        movable: (K) -> Boolean = { true },
        move: (List<K>, K, Int) -> List<K> = ::swap,
    ): Pair<List<K>, Float> {
        var w = order
        var y = offset
        while (true) {
            val i = w.indexOf(held)
            if (i < 0) break
            val next = (i + 1 until w.size).firstOrNull { movable(w[it]) }?.let { w[it] }
            val prev = (i - 1 downTo 0).firstOrNull { movable(w[it]) }?.let { w[it] }
            val nextH = next?.let(height) ?: 0
            val prevH = prev?.let(height) ?: 0
            if (next != null && nextH > 0 && y > nextH / 2f) {
                w = move(w, held, 1); y -= nextH
            } else if (prev != null && prevH > 0 && y < -prevH / 2f) {
                w = move(w, held, -1); y += prevH
            } else break
        }
        return w to y
    }

    fun <K> swap(order: List<K>, k: K, by: Int): List<K> {
        val i = order.indexOf(k)
        val j = i + by
        if (i < 0 || j !in order.indices) return order
        return order.toMutableList().apply { this[i] = this[j]; this[j] = k }
    }

    const val ZONE_DP = 56f
    const val MAX_DP_PER_S = 600f
    const val ARM_DP = 8f

    fun speed(finger: Float, height: Float, zone: Float, max: Float, armedTop: Boolean = true, armedBottom: Boolean = true): Float {
        if (height <= 0f || zone <= 0f) return 0f
        val z = minOf(zone, height / 2f)
        return when {
            finger < z && armedTop -> -max * ((z - finger) / z).coerceAtMost(1f)
            finger > height - z && armedBottom -> max * ((finger - (height - z)) / z).coerceAtMost(1f)
            else -> 0f
        }
    }

    class Edge(start: Float, height: Float, zone: Float, private val arm: Float) {
        private val z = minOf(zone, height / 2f)
        private val startY = start
        var top = start >= z
            private set
        var bottom = start <= height - z
            private set

        fun at(finger: Float) {
            if (!top && startY - finger >= arm) top = true
            if (!bottom && finger - startY >= arm) bottom = true
        }
    }
}
