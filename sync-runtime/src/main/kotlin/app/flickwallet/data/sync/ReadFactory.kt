package app.flickwallet.data.sync

import java.util.concurrent.atomic.AtomicLong
import app.flickwallet.sync.provider.ProviderNode
import app.flickwallet.sync.provider.ProviderSession
import app.flickwallet.sync.provider.HeightWindow
import kotlinx.coroutines.CoroutineScope
import app.flickwallet.time.Clock

object ReadFactory {
    fun <P : Any, D : Any, B : Any> providers(peers: List<Pair<P, ProviderNode>>, bounds: HeightWindow) =
        ProviderSession.create<P, D, B>(peers, bounds)

    fun install(scope: CoroutineScope, clock: Clock, reader: ReadBridge, counters: SyncCounters,
        ticks: AtomicLong) =
        ReadOrder.mailbox(scope, clock, reader, counters, ticks)
}
