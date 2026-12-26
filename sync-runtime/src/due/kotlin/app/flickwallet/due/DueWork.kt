package app.flickwallet.due

interface DueWork {
    suspend fun runSyncRound()
    suspend fun runHistoryStep(maxMs: Long): Boolean
    suspend fun runPendingCheck(): Boolean
}

interface DueHost {
    val dueWork: DueWork
}
