package app.flickwallet.data.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import app.flickwallet.data.btc.BtcIndexerException
import app.flickwallet.data.btc.BtcSync
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.store.WalletEntry

class BtcChainSync(
    btc: BtcSync,
    entries: suspend () -> List<WalletEntry>,
    scope: CoroutineScope,
    clock: Clock,
    pollMs: Long = POLL_MS,
    seat: ReadSeat,
) : MailboxChain(BtcReader(btc), entries, scope, clock, pollMs, seat.installation) {
    val tip: StateFlow<Long?> get() = head

    class BtcReader(private val btc: BtcSync) : WalletReader {
        override val jobKind = KIND
        override suspend fun reads(wallet: WalletEntry) = wallet.btcXpub != null || (wallet.watch && wallet.btcAddress != null)
        override val noKeyError = NO_KEY
        override suspend fun sync(wallet: WalletEntry): Long? = btc.sync(wallet)
        override fun onNetworkBack() = btc.onNetworkBack()
        override val pollMs = POLL_MS
    }

    companion object {
        const val KIND = "btc"

        fun isRateLimit(e: Throwable): Boolean = e is BtcIndexerException && e.retryAfterMs != null && !e.unreachable

        const val NO_KEY = "No Bitcoin key for this wallet"

        const val POLL_MS = 60_000L
    }
}
