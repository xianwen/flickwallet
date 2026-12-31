package app.flickwallet.data.sync

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import app.flickwallet.data.live.LiveState

interface ChainLifecycle {
    fun setWallets(list: List<SyncWallet>)

    fun setVisible(walletId: Long?)

    val state: StateFlow<LiveState>

    fun refreshDue(walletId: Long): Boolean

    fun onForeground()

    fun onBackground()

    suspend fun runBackgroundOnce(skipRecent: Boolean = true)

    fun onNetworkBack()

    fun outstanding(job: kotlinx.coroutines.Job) {}

    fun stop()

    suspend fun awaitIdle()
}

interface ChainSync : ChainLifecycle {
    suspend fun refresh(walletId: Long?, manual: Boolean = true, onLeadDone: (ok: Boolean) -> Unit = {}): Boolean
}

fun launchOutstanding(
    scope: kotlinx.coroutines.CoroutineScope,
    counted: List<ChainLifecycle>,
    block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit,
): kotlinx.coroutines.Job {
    val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY, block = block)
    counted.forEach { it.outstanding(job) }
    job.start()
    return job
}
