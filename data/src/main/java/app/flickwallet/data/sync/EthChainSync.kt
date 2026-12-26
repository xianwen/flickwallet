package app.flickwallet.data.sync

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import app.flickwallet.data.net.NetFailure
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.rpc.RpcException
import app.flickwallet.data.store.WalletEntry

class EthChainSync(val engine: SyncEngine, entries: suspend () -> List<WalletEntry>, scope: CoroutineScope, clock: Clock, seat: ReadSeat) :
    MailboxChain(EthReader(engine), entries, scope, clock, installation = seat.installation) {
    init { engine.bind(this) }

    internal class EthReader(private val engine: SyncEngine) : WalletReader {
        override val jobKind = "eth"
        override suspend fun reads(wallet: WalletEntry) = wallet.address != null
        override val noKeyError = "No Ethereum address"
        override val lifecycle: ChainLifecycle get() = engine
        override fun onNetworkBack() = engine.onNetworkBack()
        override val pollMs = Long.MAX_VALUE

        override suspend fun sync(wallet: WalletEntry): Long? {
            val order = checkNotNull(coroutineContext[ReadOrder])
            engine.asked[order] = -1
            try {
                try {
                    engine.read(wallet.id)
                } catch (e: RpcException.Finality) {
                    if (DispatchWindow.manual()) engine.onFinality(wallet.id, e)
                    if ((engine.asked[order] ?: -1) < 0) throw e
                }
                val at = engine.asked.getValue(order)
                if (at < 0) throw IllegalStateException(NOT_VERIFIED)
                engine.checked.commit(order, engine.repoFor(wallet.id), at, engine.clock.nowMs())
                return at
            } catch (e: RpcException.RateLimited) {
                throw NetFailure.RateLimited(e.retryAfterMs)
            } catch (e: RpcException.Timeout) {
                throw NetFailure.Timeout(e)
            } finally {
                engine.asked.remove(order)
            }
        }
    }

    companion object {
        const val NOT_VERIFIED = "The round did not verify this wallet"
    }
}
