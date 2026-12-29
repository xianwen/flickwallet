package app.flickwallet.data.sync

import app.flickwallet.data.protocol.TronProfile
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import app.flickwallet.data.chain.tron.TronSync
import app.flickwallet.data.diag.Diag
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.store.WalletEntry

import app.flickwallet.core.ChainKind
import app.flickwallet.data.assembly.ReadInstallation
import app.flickwallet.data.chain.tron.TronProviders
import app.flickwallet.data.model.TronNetwork
import app.flickwallet.data.net.ResumeGrace
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.WalletGroups
import app.flickwallet.data.store.Wallets
class TronChainSync internal constructor(
    val tron: TronSync,
    entries: suspend () -> List<WalletEntry>,
    scope: CoroutineScope,
    clock: Clock,
    pollMs: Long = POLL_MS,
) : MailboxChain(TronReader(tron, scope), entries, scope, clock, pollMs, installation = tron.installation) {
    init { tron.bind(mailbox) }

    fun beginFee(id: Long) = tron.reserveFee(id)

    val tip: StateFlow<Long?> get() = head

    internal class TronReader(private val tron: TronSync, private val scope: CoroutineScope) : WalletReader {
        override fun retired(id: Long) = tron.retire(id)
        override val jobKind = KIND
        override suspend fun reads(wallet: WalletEntry) = tron.tronAddress(wallet.id) != null
        override val noKeyError = NO_KEY
        override suspend fun sync(wallet: WalletEntry): Long? {
            val order = tron.authority(wallet.id)
            val tip = tron.sync(wallet)
            val parent = kotlin.coroutines.coroutineContext[ReadOrder]
            if (parent != null && (!parent.current() || !parent.committed)) return tip
            scope.launch(order) {
                try {
                    if (order.current()) tron.backfillSenders(wallet.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (Diag.on) Diag.trace("tron backfill-senders failed (${e.javaClass.simpleName}); next read retries")
                }
            }
            return tip
        }
        override fun onNetworkBack() = tron.onNetworkBack()
        override val pollMs = POLL_MS
    }

    companion object {
        internal fun create(store: Store, installation: ReadInstallation,
            net: TronNetwork,
            scope: CoroutineScope, clock: Clock, grace: ResumeGrace): TronChainSync {
            val accounts = WalletGroups(store)
            val wallets = Wallets(store)
            val providers = TronProviders.of(net, clock, installation, grace)
            val tron = TronSync(store, providers, { accounts.keys(it)[ChainKind.TRON]?.address }, clock, installation, keyed = true)
            return TronChainSync(tron, wallets::list, scope, clock)
        }

        const val KIND = "tron"
        const val NO_KEY = "No Tron key for this wallet"

        const val POLL_MS = TronProfile.POLL_MS
    }
}
