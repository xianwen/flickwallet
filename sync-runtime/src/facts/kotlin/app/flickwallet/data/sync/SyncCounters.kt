package app.flickwallet.data.sync

import java.util.concurrent.atomic.AtomicLong

class SyncCounters {
    val joinedUserIntent = AtomicLong()
    val staleCommitRejected = AtomicLong()
    val publishSplit = AtomicLong()
    val attempts = AtomicLong()
    val timedOut = AtomicLong()
    val rateLimited = AtomicLong()

    fun checkPublication(read: ChainReadState?, error: String?, outstanding: Int, ordered: Boolean = true) {
        val backoffSplit = read != null && (read.failures > 0) != (read.retryAtMs != null)
        val countSplit = (read?.reading == true) != (outstanding > 0) || (ordered && read?.outstanding != outstanding)
        if (backoffSplit || read?.error != error || countSplit) {
            publishSplit.incrementAndGet()
        }
    }
}
