package app.flickwallet.model

import kotlinx.coroutines.CoroutineScope
import app.flickwallet.core.ChainKind
import app.flickwallet.core.FlickCore
import app.flickwallet.core.Network
import app.flickwallet.data.chain.tron.TronHistorySource
import app.flickwallet.data.chain.tron.TronProviders
import app.flickwallet.data.chain.tron.TronSync
import app.flickwallet.data.model.TronNetwork
import app.flickwallet.data.store.Store
import app.flickwallet.data.sync.TronChainSync

import app.flickwallet.data.health.HostState
import app.flickwallet.data.net.ResumeGrace
import app.flickwallet.data.rpc.Clock
internal class TronWiring(
    private val scope: CoroutineScope,
    private val database: Lazy<Store.Launch>,
    private val accounts: AccountSession,
    private val coreNetwork: Network,
    private val engineClockOf: () -> Clock,
) {
    private val store: Store get() = database.value.store
    private val engineClock: Clock get() = engineClockOf()

    val net: TronNetwork by lazy { DebugEndpoints.tronNetwork(TronNetwork.of(coreNetwork)) }

    private val keyed = KeyedChain(scope, accounts, ChainKind.TRON) { store }
    val hasKeys get() = keyed.hasKeys
    var onKeys: () -> Unit
        get() = keyed.onKeys
        set(value) { keyed.onKeys = value }
    fun start() = keyed.start()
    internal fun keysStored() = keyed.keysStored()
    val addresses get() = keyed.addresses
    fun inputsOf(id: Long) = keyed.inputsOf(id)

    private val made = kotlinx.coroutines.flow.MutableStateFlow(false)

    private val syncLazy = lazy {
        check(net.check(FlickCore.tronKnownTokens(coreNetwork))) { "Tron USDT contract differs from the core's list" }
        store.tron(database.value, net, scope, engineClock, ResumeGrace.shared)
    }

    val tronSync: TronChainSync
        get() = syncLazy.value.also { if (!made.value) made.value = true }

    val syncStarted: Boolean get() = syncLazy.isInitialized()

    val reads by lazy { readsWhenMade(made, scope) { tronSync.reads } }

    val history: TronHistorySource by lazy { TronHistorySource(tronSync.tron, engineClock) }

    fun servers(): List<HostState> {
        if (!syncStarted) return net.providers.map {
            HostState(it.host, roles = if (it.historyUrl != null) HostState.BOTH else HostState.READ)
        }
        return tronSync.tron.providers.hosts()
    }

    suspend fun probe() {
        if (!syncStarted) return
        tronSync.tron.providers.probe()
    }
}
