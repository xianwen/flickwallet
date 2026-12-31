package app.flickwallet.model

import app.flickwallet.data.btc.BtcReceiveGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.flickwallet.core.ChainKind
import app.flickwallet.core.Network
import app.flickwallet.data.store.Store

import app.flickwallet.BuildConfig
import app.flickwallet.core.security.EndpointSecrets
import app.flickwallet.data.btc.BtcIndexer
import app.flickwallet.data.btc.BtcNetwork
import app.flickwallet.data.btc.BtcRouter
import app.flickwallet.data.btc.BtcServerRole
import app.flickwallet.data.btc.BtcServers
import app.flickwallet.data.btc.BtcSync
import app.flickwallet.data.btc.FailoverIndexer
import app.flickwallet.data.btc.MeasuredIndexer
import app.flickwallet.data.btc.OwnServerFallback
import app.flickwallet.data.btc.RefusingIndexer
import app.flickwallet.data.btc.electrum.ElectrumIndexer
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.sync.BtcChainSync
import app.flickwallet.data.sync.ChainReadState
import app.flickwallet.data.sync.ReadSeat
import app.flickwallet.data.sync.launchOutstanding
internal class BtcWiring(
    private val scope: CoroutineScope,
    private val database: Lazy<Store.Launch>,
    private val accounts: AccountSession,
    private val coreNetwork: Network,
    private val engineClockOf: () -> Clock,
) {
    private val store: Store get() = database.value.store
    private val engineClock: Clock get() = engineClockOf()

    val btcNet: BtcNetwork = BtcNetwork.of(coreNetwork)
    val btc: BtcSync by lazy {
        BtcSync(
            store, accounts.wallets, btcNet, btcIndexer,
            requests = btcGate.counter,
            log = if (BuildConfig.DEBUG) { line -> android.util.Log.i("FlickBtcReq", line) } else null,
        )
    }

    private val gate by lazy { BtcReceiveGate(accounts.wallets) }

    val receive: StateFlow<Map<Long, String>?> by lazy {
        gate.receive().flowOn(Dispatchers.IO).stateIn(scope, SharingStarted.Eagerly, null)
    }

    val own: StateFlow<Map<String, Long>?> by lazy {
        gate.owners().flowOn(Dispatchers.IO).stateIn(scope, SharingStarted.Eagerly, null)
    }

    suspend fun fillReceive() {
        try {
            withContext(Dispatchers.IO) { btc.fillReceive(accounts.wallets.all()) }
        } finally {
            gate.filled()
            receive
            own
        }
    }

    val btcServers = BtcServers(now = { engineClock.nowMs() }, mono = { engineClock.elapsedMs() })
    val btcGate = btcNet.gate()

    private val publicIndexer: BtcIndexer by lazy { DebugEndpoints.btcIndexer(btcNet.indexer(btcServers, btcGate)) }

    val router: BtcRouter by lazy { BtcRouter(publicIndexer) }
    internal val btcIndexer: BtcIndexer get() = router
    private val publicFailover get() = publicIndexer as? FailoverIndexer
    private val publicMembers get() = publicFailover?.members ?: listOf(publicIndexer)

    fun publicBtcHosts(): List<String> = publicMembers.map { it.host }

    fun btcServerRoles(): List<BtcServerRole> =
        publicFailover?.roles() ?: listOf(BtcServerRole(publicIndexer.host, true, null))

    suspend fun probeBtcServers() = kotlinx.coroutines.coroutineScope {
        val own = router.ownIndexer
        val targets = if (own != null) listOf(own) else publicMembers
        targets.map { m -> launch { runCatching { m.tipHeight() } } }.forEach { it.join() }
    }

    private val ownSecrets by lazy {
        EndpointSecrets(
            accounts.noBackupDir,
            EndpointSecrets.BTC_SERVER_FILE,
            EndpointSecrets.BTC_SERVER_ALIAS,
        )
    }

    private val _ownServer = kotlinx.coroutines.flow.MutableStateFlow<OwnBtcServer?>(null)

    val ownServer: StateFlow<OwnBtcServer?> = _ownServer

    private val _certChanged = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    val certChanged: StateFlow<String?> = _certChanged

    private val _ownUnreadable = kotlinx.coroutines.flow.MutableStateFlow(false)

    val ownUnreadable: StateFlow<Boolean> = _ownUnreadable

    private var forgotten: OwnBtcServer? = null

    private val ownLock = kotlinx.coroutines.sync.Mutex()

    suspend fun loadOwn() = withContext(Dispatchers.IO) {
        ownLock.withLock {
            try {
                when (val l = OwnBtcServer.load({ ownSecrets.exists && !accounts.wipe.hides(EndpointSecrets.BTC_SERVER_FILE) }, { ownSecrets.load() })) {
                    OwnBtcLoad.None -> publish(null)
                    is OwnBtcLoad.Ok -> publish(l.server)
                    OwnBtcLoad.Unreadable -> refuseAll()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                refuseAll()
                throw e
            } catch (e: Exception) {
                refuseAll()
            }
        }
    }

    private fun publish(s: OwnBtcServer?) {
        if (route(s)) {
            _ownUnreadable.value = false
            _ownServer.value = s
        } else refuseAll()
    }

    private fun refuseAll() {
        closeOwn()
        _certChanged.value = null
        router.use(RefusingIndexer(), OwnServerFallback.NEVER)
        _ownServer.value = null
        _ownUnreadable.value = true
    }

    private fun route(s: OwnBtcServer?): Boolean {
        closeOwn()
        _certChanged.value = null
        if (s == null || !s.on) {
            router.use(null)
            return true
        }
        val electrum = try {
            ElectrumIndexer(s.host, s.port, s.tls, s.pin, coreNetwork, onCertChanged = { sha -> _certChanged.value = sha })
        } catch (e: IllegalArgumentException) {
            return false
        }
        ownElectrum = electrum
        router.use(MeasuredIndexer(electrum, btcServers), OwnServerFallback.NEVER)
        return true
    }

    private var ownElectrum: ElectrumIndexer? = null

    private fun closeOwn() {
        ownElectrum?.close()
        ownElectrum = null
    }

    private suspend fun store(s: OwnBtcServer?, refresh: Boolean = true) = withContext(Dispatchers.IO) {
        ownLock.withLock {
            if (s == null) ownSecrets.destroy() else ownSecrets.save(s.encode())
            publish(s)
        }
        if (refresh) launchRead { runCatching { btcSync.runBackgroundOnce(skipRecent = false) } }
    }

    suspend fun saveOwn(s: OwnBtcServer) {
        forgotten = null
        store(s.copy(on = true))
    }

    suspend fun usePublic() {
        val s = _ownServer.value
        when {
            s != null -> store(s.copy(on = false))
            _ownUnreadable.value -> store(null)
        }
    }

    suspend fun trustNew(sha256: String) = _ownServer.value?.let { store(it.copy(pin = sha256, on = true)) }

    suspend fun forgetOwn(): String? {
        val s = _ownServer.value ?: return null
        forgotten = s
        store(null)
        return s.host
    }

    suspend fun undoForget() = forgotten?.let { f -> forgotten = null; store(f) }

    suspend fun wipeOwn() {
        forgotten = null
        store(null, refresh = false)
    }

    suspend fun tryOwnNow() {
        router.onNetworkBack()
        runCatching { router.ownIndexer?.tipHeight() }
    }
    private val btcSyncLazy = lazy {
        BtcChainSync(btc, { accounts.wallets.list() }, scope, engineClock,
            seat = ReadSeat.of(database.value))
    }

    val btcSync: BtcChainSync by btcSyncLazy

    val syncStarted: Boolean get() = btcSyncLazy.isInitialized()

    val btcTip: StateFlow<Long?> get() = btcSync.tip

    val btcReads: StateFlow<Map<Long, ChainReadState>> get() = btcSync.reads

    fun refreshBtc(id: Long, manual: Boolean = true) {
        launchRead { runCatching { btcSync.refresh(id, manual) } }
    }

    private fun launchRead(block: suspend () -> Unit) =
        launchOutstanding(scope, if (syncStarted) listOf(btcSync) else emptyList()) { block() }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun btcInputsOf(id: Long): kotlinx.coroutines.flow.Flow<ChainInputs> =
        accounts.walletList.map { l -> l.firstOrNull { it.id == id } }.map { it?.btcAddress?.let { _ -> it } }.distinctUntilChanged { a, b -> a?.btcAddress == b?.btcAddress }
            .flatMapLatest { e ->
                val r = e?.let { btc.repository(it) }
                if (r == null) kotlinx.coroutines.flow.flowOf(ChainInputs.none(ChainKind.BTC))
                else combine(r.observeBalances(), r.observeActivityRows(), r.observeBtcReceiving()) { b, a, rec ->
                    val btc = AssetId.BTC
                    ChainInputs(
                        ChainKind.BTC, e.btcAddress, b.filterKeys { it.chain == ChainKind.BTC }, a.rows, a.hidden.map { it.row },
                        if (rec > 0) mapOf(btc to java.math.BigInteger.valueOf(rec)) else emptyMap(),
                        notSpam = a.hidden.filter { !it.reason.spam }.mapTo(HashSet()) { it.row.id },
                    )
                }
            }
}
