package app.flickwallet.data.btc

object BtcRefusalCheck {
    fun witnesses(indexer: BtcIndexer, refusedBy: String?): List<BtcIndexer> = when (indexer) {
        is BtcRouter -> {
            val own = indexer.ownIndexer
            when {
                own == null -> witnesses(indexer.publicIndexer, refusedBy)
                refusedBy == null || refusedBy == own.host -> emptyList()
                indexer.fallback == OwnServerFallback.PUBLIC_ON_FAILURE -> witnesses(indexer.publicIndexer, refusedBy)
                else -> emptyList()
            }
        }
        is FailoverIndexer -> {
            val at = indexer.members.indexOfFirst { it.host == refusedBy }
            when {
                at < 0 -> indexer.primaries
                at < FailoverIndexer.COLD_RACE -> indexer.primaries.filter { it.host != refusedBy }
                else -> indexer.members.filter { it.host != refusedBy }
            }
        }
        else -> indexer.members.filter { refusedBy == null || it.host != refusedBy }.takeIf { indexer.members.size > 1 } ?: emptyList()
    }
}
