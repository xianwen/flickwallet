package app.flickwallet.data.net

class SlowRule(private val limitMs: Long = LIMIT_MS, private val needed: Int = NEEDED) {
    private val last = ArrayDeque<Long>()

    fun record(ms: Long) {
        last.addLast(ms)
        if (last.size > needed) last.removeFirst()
    }

    val slow: Boolean get() = last.size == needed && last.all { it > limitMs }

    companion object {
        const val LIMIT_MS = 1_500L
        const val NEEDED = 3
    }
}
