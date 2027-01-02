package app.flickwallet.model

import app.flickwallet.data.diag.Diag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import app.flickwallet.core.ChainKind
import app.flickwallet.data.eth.EthReads
import app.flickwallet.data.live.LiveState
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.store.WalletRepository
import app.flickwallet.data.sync.PassRegistration
import app.flickwallet.observation.RefreshView.Mark
import app.flickwallet.observation.view
import app.flickwallet.data.sync.EthChainSync
import app.flickwallet.data.sync.ReadSeat
import app.flickwallet.data.sync.SyncEngine
import app.flickwallet.data.sync.SyncWallet

import app.flickwallet.data.chain.ChainRegistry
import app.flickwallet.data.live.CheckedStore
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.sync.FinalityPass
import app.flickwallet.notify.TxNotifier
import app.flickwallet.observation.RefreshView
internal class LiveSync(
    private val scope: CoroutineScope,
    private val dispatchRoot: () -> java.io.File,
    private val net: EthNetwork,
    private val accounts: AccountSession,
    private val checked: CheckedStore,
    private val readsOf: () -> EthReads,
    private val history: HistoryCoordinator,
    private val market: Market,
    private val btcw: BtcWiring,
    private val engineClockOf: () -> Clock,
    private val notifierOf: () -> TxNotifier,
    private val loadWallet: suspend () -> Unit,
    private val chainsOf: () -> ChainRegistry,
    private val seatOf: () -> ReadSeat,
) {
    private val reads: EthReads get() = readsOf()
    private val engineClock: Clock get() = engineClockOf()
    private val notifier: TxNotifier get() = notifierOf()

    internal val _liveState = MutableStateFlow(LiveState())
    internal val _refresh = MutableStateFlow(RefreshMarks())

    private val flights by lazy { RefreshFlights(scope) }

    internal val refreshActive: StateFlow<Set<Long>> get() = flights.active

    val refreshEnds: StateFlow<RefreshStates.End?> = _refresh.view { it.end }

    private val _wsEndpoint = MutableStateFlow<String?>(null)
    val wsEndpoint: StateFlow<String?> = _wsEndpoint

    @Volatile private var _sync: SyncEngine? = null
    private val syncMade = Any()

    internal val engineOrNull: SyncEngine? get() = _sync

    val eth: EthChainSync get() = ethLazy.value.also { if (!ethMade.value) ethMade.value = true }
    private val ethLazy = lazy { EthChainSync(sync, { accounts.wallets.list() }, scope, engineClockOf(), seatOf()) }
    private val ethMade = MutableStateFlow(false)
    internal val ethQuiet get() = !ethLazy.isInitialized() || ethLazy.value.quiet()

    val ethReads by lazy { readsWhenMade(ethMade, scope) { eth.reads } }

    val sync: SyncEngine
        get() = _sync ?: synchronized(syncMade) {
            _sync ?: SyncEngine.create(
                reads, DebugEndpoints.override(net.defaultEndpoints), dispatchRoot, { id -> accounts.repoFor(id) }, scope,
                onHole = { id -> history.onHistoryHole(id) },
                onFinality = { id, e -> history.showFinalityFailure(id, e) },
                clock = engineClock,
                checked = checked,
                busyWallets = { accounts.wallets.withOpenSends() },
            ).also { e ->
                _sync = e
                scope.launch { e.state.collect { _liveState.value = it } }
                scope.launch { e.wsEndpoint.collect { _wsEndpoint.value = it } }
            }
        }

    private fun readWallets() =
        accounts._walletList.value.filter { it.saved && it.id !in accounts.removedIds && (!it.hidden || it.id == accounts._wallet.value?.id) }
            .map { SyncWallet(it.id, it.address.orEmpty(), app.flickwallet.data.store.WalletRules.storedText(app.flickwallet.data.store.WalletRules.NameKind.ACCOUNT, it.name, it.nameN), it.accountIndex ?: 0, watched = it.target?.chain?.name?.takeIf { _ -> it.watch }) }

    @Synchronized
    internal fun syncWallets(build: Boolean = true) {
        chainsOf().setWallets(readWallets(), accounts._wallet.value?.id, build)
        btcw.btcGate.visibleWallet = accounts._wallet.value?.id
    }

    private var walletWatch: Job? = null

    internal fun onNetworkBack() {
        chainsOf().onNetworkBack()
        if (_sync?.foreground == true) scope.launch {
            accounts._wallet.value?.let { history.requestSwipeCatchUp(it.id) }
        }
    }

    internal val _liveStarted = MutableStateFlow(false)
    internal var liveStarted: Boolean
        get() = _liveStarted.value
        set(v) { _liveStarted.value = v }

    internal fun startLive() {
        val id = accounts._wallet.value?.id ?: return
        liveStarted = true
        market.startFees()
        syncWallets()
        if (walletWatch?.isActive != true) {
            walletWatch = scope.launch { combine(accounts._walletList, accounts._wallet) { _, _ -> }.collect { syncWallets() } }
        }
        scope.launch { history.requestCatchUp() }
        chainsOf().onForeground()
        history.startHistory()
    }

    @Synchronized
    fun pull(id: Long, address: String): Boolean {
        val selected = accounts._wallet.value ?: return false
        return PassRegistration.matches(id, address, selected.id to selected.address.orEmpty()) && startTap(selected) != null
    }

    @Synchronized
    fun checkSend(original: WalletInfo) {
        val selected = accounts._wallet.value ?: return
        if (PassRegistration.matches(original.id, original.address.orEmpty(), selected.id to selected.address.orEmpty())) startTap(selected)
    }

    @Synchronized
    private fun startTap(wallet: WalletInfo): Pair<Job, Job>? {
        val timer = engineClock
        val id = wallet.id
        val address = wallet.address
        if (!scope.isActive) return null
        syncWallets()
        val tap = flights.accept(id, timer, refreshBoundMs, chainsOf()) ?: return null
        if (address != null) history.capture(id, address)
        _refresh.update { it.copy(refreshing = it.refreshing + id, ethPending = it.ethPending + id, chainResults = it.chainResults + (id to emptyMap())) }
        val priceRead = market.refreshPrices()
        fun record(kind: ChainKind, ok: Boolean) = synchronized(this) {
            if (flights.owns(id, tap)) _refresh.update { r ->
                r.copy(chainResults = r.chainResults + (id to (r.chainResults[id].orEmpty() + (kind to ok))))
            }
        }
        val decides = decides(id, address)
        val chainRead = scope.launch {
            deliverResults(tap.registered, ::record)
        }
        val terminal = scope.launch {
            history.resetHistoryEpisode(id)
            history.restartHistory()
            if (address != null) history.openCaptured(id, address)
            tap.registered.settle(
                this@LiveSync, _refresh, priceRead, chainRead, refreshHoldMs,
                checked, { address == null || history.awaitNewest(id, address) }, flights.requests, { id in accounts.removedIds },
                after = decides, record = ::record,
            )
        }
        return chainRead to terminal
    }

    private val deliverResults: suspend (ChainRegistry.Registration,
        (ChainKind, Boolean) -> Unit) -> Unit = { registered, record ->
        chainsOf().refreshEach(registered, skip = decides(registered.walletId), onResult = record)
    }

    private fun decides(id: Long, address: String? = accounts._walletList.value.firstOrNull { it.id == id }?.address): ChainKind =
        if (address != null) ChainKind.ETH else accounts._walletList.value.firstOrNull { it.id == id }?.target?.chain ?: ChainKind.ETH

    @Synchronized internal fun forget(id: Long) {
        flights.forget(id)
        _refresh.update { it.forget(id) }
    }

    private val refreshHoldMs: Long = CheckedStore.REFRESH_BOUND_MS

    private val refreshBoundMs: Long = CheckedStore.REFRESH_BOUND_MS

    suspend fun pendingCheck(): Boolean {
        if (accounts._wallet.value == null) loadWallet()
        if (accounts._wallet.value == null) return false
        market.refreshPrices().await()
        syncWallets()
        runCatching { sync.runBackgroundOnce(skipRecent = false) }
        return anyWatched()
    }

    suspend fun syncRound() {
        if (accounts._wallet.value == null) loadWallet()
        if (Diag.on) Diag.trace("round start wallets=${accounts._walletList.value.size} wallet_loaded=${accounts._wallet.value != null}")
        if (accounts._wallet.value == null) return
        notifier.watch(scope)
        market.refreshPrices().await()
        syncWallets()
        val error = try {
            chainsOf().runBackgroundOnce()
            null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            e
        }
        try {
            notifier.run()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (Diag.on) Diag.trace("notify pass result=error ${e.javaClass.simpleName}")
        }
        if (Diag.on) Diag.trace("round end result=${error?.javaClass?.simpleName ?: "ok"}")
        error?.let { throw it }
    }

    internal suspend fun anyWatched(): Boolean = accounts._walletList.value.filter { it.address != null }.any { e ->
        val r = accounts.repoFor(e.id, e.address)
        r.watched().isNotEmpty() || r.supersededWatch().isNotEmpty()
    }

    suspend fun finalityEvidence(id: Long, address: String) =
        accounts.repoFor(id, address).meta(FinalityPass.META_FINALITY)

    val head: StateFlow<Long?> by lazy { _liveState.map { it.head }.stateIn(scope, SharingStarted.Eagerly, null) }
}

internal data class RefreshMarks(
    val refreshing: Set<Long> = emptySet(),
    val failedAt: Map<Long, Long> = emptyMap(),
    val failedShown: Map<Long, Long> = emptyMap(),
    val chainResults: Map<Long, Map<ChainKind, Boolean>> = emptyMap(),
    val ethPending: Set<Long> = emptySet(),
    val end: RefreshStates.End? = null,
) : RefreshView<RefreshMarks> {
    override fun settlement(wallet: Long, mark: Mark, now: Long, shown: Map<Long, Long>): RefreshMarks = when (mark) {
        Mark.RETIRED -> forget(wallet)
        Mark.SKIPPED -> copy(refreshing = refreshing - wallet, ethPending = ethPending - wallet, chainResults = chainResults - wallet)
        Mark.SHOWN -> copy(ethPending = ethPending - wallet, failedAt = failedAt - wallet, failedShown = failedShown - wallet)
        Mark.FAILED -> copy(
            ethPending = ethPending - wallet,
            failedAt = failedAt + (wallet to (failedAt[wallet]?.takeIf { failed(wallet, shown) } ?: now)),
            failedShown = failedShown + (wallet to (shown[wallet] ?: 0L)),
        )
    }

    override fun withoutSpinner(wallet: Long) = copy(refreshing = refreshing - wallet)
    override fun ended(wallet: Long, ok: Boolean) =
        copy(refreshing = refreshing - wallet, end = RefreshStates.End(wallet, ok, (end?.seq ?: 0L) + 1, chainResults[wallet].orEmpty()))

    fun failed(id: Long, shown: Map<Long, Long>): Boolean =
        id in failedAt && (shown[id] ?: 0L) <= (failedShown[id] ?: 0L)

    fun forget(id: Long) = copy(refreshing = refreshing - id, failedAt = failedAt - id, failedShown = failedShown - id, chainResults = chainResults - id, ethPending = ethPending - id)

    fun chainPending(id: Long, chain: ChainKind): Boolean = id in refreshing && chain !in chainResults[id].orEmpty()
}
