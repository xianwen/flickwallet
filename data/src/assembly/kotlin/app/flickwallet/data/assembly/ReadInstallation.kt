package app.flickwallet.data.assembly

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import app.flickwallet.data.sync.ReadBridge
import app.flickwallet.data.sync.ReadFactory
import app.flickwallet.data.sync.SyncCounters
import app.flickwallet.time.Clock

import app.flickwallet.data.sync.ReadMailbox
import app.flickwallet.sync.provider.HeightWindow
import app.flickwallet.sync.provider.ProviderNode
import app.flickwallet.sync.provider.ProviderSession
class ReadInstallation private constructor() {
    internal companion object {
        @JvmSynthetic
        fun issue() = ReadInstallation()
    }

    private var routesInstalled = false

    @Synchronized fun <P : Any, D : Any, B : Any> providers(
        peers: List<Pair<P, ProviderNode>>, bounds: HeightWindow,
    ): ProviderSession<P, D, B> {
        check(!routesInstalled && !used)
        routesInstalled = true
        return ReadFactory.providers(peers, bounds)
    }

    private var used = false

    @Synchronized fun bind(scope: CoroutineScope, clock: Clock, reader: ReadBridge,
        counters: SyncCounters, ticks: AtomicLong): ReadMailbox {
        check(!used)
        used = true
        return ReadFactory.install(scope, clock, reader, counters, ticks)
    }
}
