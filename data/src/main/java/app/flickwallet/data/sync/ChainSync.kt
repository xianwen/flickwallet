package app.flickwallet.data.sync

import kotlinx.coroutines.flow.StateFlow
import app.flickwallet.data.live.LiveState

interface ChainLifecycle {
    fun setWallets(list: List<SyncWallet>)

    fun setVisible(walletId: Long?)

    val state: StateFlow<LiveState>

    fun refreshDue(walletId: Long): Boolean

    fun onForeground(read: (suspend () -> Unit)?)

    fun onBackground()

    suspend fun runBackgroundOnce(skipRecent: Boolean = true)

    fun onNetworkBack()

    fun stop()

    suspend fun awaitIdle()
}

interface ChainSync : ChainLifecycle {
    suspend fun refresh(walletId: Long?, manual: Boolean = true, onLeadDone: (ok: Boolean) -> Unit = {}): Boolean
}
