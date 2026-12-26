package app.flickwallet.data.sync

object PassOrder {
    fun matches(id: Long, address: String, current: Pair<Long, String>?) =
        current?.first == id && current.second == address

    suspend fun dispatch(id: Long, address: String, current: Pair<Long, String>?, read: suspend () -> Unit): Boolean {
        if (current?.first != id || !current.second.equals(address, ignoreCase = true)) return false
        read()
        return true
    }

    fun visible(id: Long, selected: Long?, read: () -> Unit) {
        if (id != selected) return
        read()
    }

    fun queue(active: Pair<Long, String>?, rest: List<Pair<Long, String>>) =
        listOfNotNull(active) + rest.filter { it.first != active?.first }

    suspend fun <S : Any> next(
        queue: List<Pair<Long, String>>, activeId: Long?, source: (Long, String) -> S?,
        runnable: suspend (S) -> Boolean, recent: suspend (S) -> Boolean, recentOnly: suspend (S) -> Boolean,
    ): Pair<Pair<Long, String>, Boolean>? {
        suspend fun ready(target: Pair<Long, String>) = runCatching {
            source(target.first, target.second)?.let { runnable(it) } == true
        }.getOrDefault(false)
        val ordered = queue.sortedBy { it.first != activeId }
        for (target in ordered) {
            val item = source(target.first, target.second) ?: continue
            if (runCatching { recent(item) }.getOrDefault(false))
                return target to runCatching { recentOnly(item) }.getOrDefault(false)
        }
        return ordered.firstOrNull { ready(it) }?.let { it to false }
    }
}
