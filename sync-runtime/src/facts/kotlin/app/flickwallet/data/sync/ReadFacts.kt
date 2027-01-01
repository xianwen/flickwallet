package app.flickwallet.data.sync

data class ChainReadState(
    val goodAtMs: Long? = null,
    val failingSinceElapsedMs: Long? = null,
    val error: String? = null,
    val reading: Boolean = false,
    val historyOnly: Boolean = false,
    val outstanding: Int = 0,
    val failures: Int = 0,
    val retryAtMs: Long? = null,
    val goodEndTick: Long? = null,
    val goodElapsedMs: Long? = null,
    val result: ReadResult? = null,
    val endedElapsedMs: Long? = null,
)

data class SyncWallet(val id: Long, val address: String, val label: String = "Wallet $id", val accountIndex: Int = 0, val watched: String? = null)

enum class Priority { USER, VISIBLE, NEIGHBOUR, BACKGROUND, BACKFILL }

enum class ReadResult { SUCCESS, FAILED, RATE_LIMITED, TIMEOUT, CANCELLED, SKIPPED }

enum class Disposition { WRITTEN, RETAINED, RETIRED }
