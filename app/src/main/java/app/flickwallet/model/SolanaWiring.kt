package app.flickwallet.model

import kotlinx.coroutines.CoroutineScope
import app.flickwallet.core.ChainKind
import app.flickwallet.core.FlickCore
import app.flickwallet.core.Network
import app.flickwallet.data.chain.solana.*
import app.flickwallet.data.model.SolanaNetwork
import app.flickwallet.data.store.Store

import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.sync.ReadSeat
internal class SolanaWiring(
    private val scope: CoroutineScope,
    private val database: Lazy<Store.Launch>,
    private val accounts: AccountSession,
    private val coreNetwork: Network,
    private val engineClockOf: () -> Clock,
) {
    private val store: Store get() = database.value.store
    private val engineClock: Clock get() = engineClockOf()

    val net by lazy { DebugEndpoints.solanaNetwork(if (coreNetwork == Network.MAINNET) SolanaNetwork.MAINNET else SolanaNetwork.DEVNET) }
    private val keyed = KeyedChain(scope, accounts, ChainKind.SOLANA) { store }
    val hasKeys get() = keyed.hasKeys
    var onKeys: () -> Unit
        get() = keyed.onKeys
        set(value) { keyed.onKeys = value }
    fun start() = keyed.start()
    internal fun keysStored() = keyed.keysStored()
    val addresses get() = keyed.addresses
    fun inputsOf(id: Long) = keyed.inputsOf(id)
    private val clientLazy = lazy { SolanaClient(net) }
    val client: SolanaClient by clientLazy

    val clientBuilt: Boolean get() = clientLazy.isInitialized()
    val reader by lazy {
        check(net.mints.values.toList() == FlickCore.solanaTokens(coreNetwork))
        SolanaSync(client, store, engineClock) { id -> accounts.groups.keys(id)[ChainKind.SOLANA]?.address }
    }
    private val syncLazy = lazy {
        SolanaChainSync(reader, { accounts.wallets.list() }, scope, engineClock, seat = ReadSeat.of(database.value))
    }
    private val made = kotlinx.coroutines.flow.MutableStateFlow(false)
    val solanaSync: SolanaChainSync
        get() = syncLazy.value.also { if (!made.value) made.value = true }
    val syncStarted get() = syncLazy.isInitialized()

    val reads by lazy { readsWhenMade(made, scope) { solanaSync.reads } }
}
