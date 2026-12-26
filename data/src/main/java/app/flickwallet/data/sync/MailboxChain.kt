package app.flickwallet.data.sync

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import app.flickwallet.data.assembly.ReadInstallation
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.rpc.sleepAware
import app.flickwallet.data.store.WalletEntry

import app.flickwallet.data.store.Store
interface WalletReader {
    val jobKind: String

    suspend fun reads(wallet: WalletEntry): Boolean

    val noKeyError: String

    suspend fun sync(wallet: WalletEntry): Long?
    fun retired(id: Long) {}

    fun onNetworkBack()

    val pollMs: Long
}

class ReadSeat internal constructor(internal val installation: ReadInstallation) {
    companion object {
        fun of(launch: Store.Launch) = ReadSeat(launch.store.installation(launch))
    }
}

abstract class MailboxChain internal constructor(
    private val reader: WalletReader,
    entries: suspend () -> List<WalletEntry>,
    scope: CoroutineScope,
    clock: Clock,
    private val pollMs: Long = reader.pollMs,
    installation: ReadInstallation,
) : ChainSync {
    private val scheduling = clock.sleepAware()
    private val scheduler = Scheduler(scheduling, Budget.UNLIMITED)
    private val driver = SyncDriver(scope, scheduling, scheduler)
    val counters get() = scheduler.counters
    internal val mailbox = registerReads(installation, scope, clock, reader, entries, driver, counters, AtomicLong())

    final override val state get() = mailbox.state
    val reads get() = mailbox.reads
    val head get() = mailbox.head
    fun backingOff(id: Long) = mailbox.backingOff(id)

    fun fee(id: Long): (String?) -> Unit = mailbox.fee(id)

    fun noteError(id: Long, message: String) = mailbox.noteError(id, message)

    final override fun setWallets(list: List<SyncWallet>) = mailbox.wallets(list)
    final override fun setVisible(walletId: Long?) = mailbox.select(walletId)
    final override fun refreshDue(walletId: Long) = mailbox.refreshDue(walletId)
    final override suspend fun refresh(walletId: Long?, manual: Boolean, onLeadDone: (Boolean) -> Unit) =
        mailbox.refresh(walletId, manual, onLeadDone)

    final override fun onForeground(read: (suspend () -> Unit)?) {
        require(read == null)
        mailbox.resume()
        driver.resume()
        driver.start()
        mailbox.foreground(pollMs)
    }

    final override fun onNetworkBack() {
        mailbox.networkBack()
        reader.onNetworkBack()
        mailbox.reconnected()
    }

    final override fun onBackground() {
        mailbox.background()
        driver.onBackground()
    }

    final override suspend fun runBackgroundOnce(skipRecent: Boolean) = mailbox.backgroundPass(skipRecent)

    final override fun stop() {
        mailbox.stop()
        driver.cancelAll()
    }

    final override suspend fun awaitIdle() = mailbox.awaitIdle()
}
