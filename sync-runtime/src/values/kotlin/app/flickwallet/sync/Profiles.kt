package app.flickwallet.sync

class Budget(val requestsPerSecond: Double, val burst: Int) {
    init {
        require(requestsPerSecond.isFinite() && requestsPerSecond > 0 && burst > 0)
    }
}

class RangeLimits(val blocks: Long, val batch: Int) {
    init { require(blocks > 0 && batch > 0) }
}

class Route(
    val id: String,
    val url: String,
    val budget: Budget,
    val pages: Budget? = null,
    val range: RangeLimits? = null,
    val socket: String? = null,
) {
    init {
        require(id.isNotBlank() && url.startsWith("https://") && url.length > 8)
        require(socket == null || (socket.startsWith("wss://") && socket.length > 6))
        require(pages == null || (pages.requestsPerSecond <= budget.requestsPerSecond && pages.burst <= budget.burst))
    }
}

class Routes(vararg routes: Route) {
    val ordered: List<Route> = java.util.List.copyOf(routes.asList())
    init {
        require(ordered.isNotEmpty() && ordered.distinctBy { it.id }.size == ordered.size)
        require(ordered.distinctBy { it.url }.size == ordered.size)
    }
}

class HeadBounds(
    val blockMs: Long,
    val maxAhead: Long,
    val maxSkewMs: Long,
    val retainedBlocks: Long,
) {
    init { require(blockMs > 0 && maxAhead > 0 && maxSkewMs >= 0 && retainedBlocks >= 0) }
    val maxAgeMs = Math.addExact(maxSkewMs, Math.multiplyExact(retainedBlocks, blockMs))
}
