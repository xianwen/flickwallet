package app.flickwallet.model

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
import app.flickwallet.data.sync.SyncEngine
import app.flickwallet.data.sync.SyncWallet

import app.flickwallet.data.chain.ChainRegistry
import app.flickwallet.data.live.CheckedStore
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.rpc.RpcException
import app.flickwallet.data.sync.FinalityPass
import app.flickwallet.data.sync.LeadView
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
    private val clock: () -> Long,
    private val notifierOf: () -> TxNotifier,
    private val loadWallet: suspend () -> Unit,
    private val chainsOf: () -> ChainRegistry,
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

    val sync: SyncEngine
        get() = _sync ?: synchronized(syncMade) {
            _sync ?: SyncEngine.create(
                reads, DebugEndpoints.override(net.defaultEndpoints), dispatchRoot, { id -> accounts.repoFor(id) }, scope,
                onHole = { id -> history.onHistoryHole(id) },
                clock = engineClock,
                checked = checked,
                busyWallets = { accounts.wallets.withOpenSends() },
            ).also { e ->
                _sync = e
                scope.launch { e.state.collect { _liveState.value = it } }
                scope.launch { e.wsEndpoint.collect { _wsEndpoint.value = it } }
            }
        }

    @Synchronized
    internal fun syncWallets() {
        val list = accounts._walletList.value.filter { it.address != null && it.id !in accounts.removedIds && (!it.hidden || it.id == accounts._wallet.value?.id) }
            .map { SyncWallet(it.id, it.address!!, it.name, it.accountIndex ?: 0) }
        chainsOf().setWallets(list, accounts._wallet.value?.id)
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
        val due = autoRefreshDue(id)
        sync.onForeground(
            read = if (!due) null else ({
                history.requestCatchUp()
                flights.requests.automatic(id) { lead -> sync.automatic(id, lead) }.first.done.await()
            }),
        )
        chainsOf().onForeground(skip = ChainKind.ETH)
        history.startHistory()
    }

    @Synchronized
    fun pull(id: Long, address: String): Boolean {
        val selected = accounts._wallet.value ?: return false
        return PassRegistration.matches(id, address, selected.id to selected.address) && startTap(selected) != null
    }

    @Synchronized
    fun checkSend(original: WalletInfo) {
        val selected = accounts._wallet.value ?: return
        if (PassRegistration.matches(original.id, original.address, selected.id to selected.address)) startTap(selected)
    }

    @Synchronized
    private fun startTap(wallet: WalletInfo): Pair<Job, Job>? {
        val timer = engineClock
        val id = wallet.id
        val address = wallet.address
        if (!scope.isActive) return null
        val tap = flights.accept(id, timer, refreshBoundMs, chainsOf()) ?: return null
        history.capture(id, address)
        _refresh.update { it.copy(refreshing = it.refreshing + id, ethPending = it.ethPending + id, chainResults = it.chainResults + (id to emptyMap())) }
        val priceRead = market.refreshPrices()
        fun record(kind: ChainKind, ok: Boolean) = synchronized(this) {
            if (flights.owns(id, tap)) _refresh.update { r ->
                r.copy(chainResults = r.chainResults + (id to (r.chainResults[id].orEmpty() + (kind to ok))))
            }
        }
        val chainRead = scope.launch {
            deliverResults(tap.registered, ::record)
        }
        val terminal = scope.launch {
            tap.registered.settle(
                this@LiveSync, _refresh, priceRead, chainRead, refreshHoldMs, clock,
                checked, { history.awaitNewest(id, address) }, flights.requests, { id in accounts.removedIds },
                read = { lead ->
                    history.openCaptured(id, address)
                    dispatchPass(tap.registered, address, lead)
                },
                joined = { flight, started ->
                    if (started) {
                        history.resetHistoryEpisode(id)
                        history.restartHistory()
                    }
                    scope.launch {
                        val error = flight.done.await()
                        if (error is RpcException.Finality) history.showFinalityFailure(id, error)
                    }
                },
                record = ::record,
            )
        }
        return chainRead to terminal
    }

    private val deliverResults: suspend (ChainRegistry.Registration,
        (ChainKind, Boolean) -> Unit) -> Unit = { registered, record ->
        chainsOf().refreshEach(registered, skip = ChainKind.ETH, onResult = record)
    }

    private val dispatchPass: suspend (ChainRegistry.Registration,
        String, LeadView) -> Boolean = { registered, address, lead ->
        val target = accounts._walletList.value.firstOrNull {
            it.id == registered.walletId && !it.hidden && it.id !in accounts.removedIds
        }
        registered.dispatch(address, target?.address?.let { target.id to it }, lead, ::syncWallets)
    }

    @Synchronized internal fun forget(id: Long) {
        flights.forget(id)
        _refresh.update { it.forget(id) }
    }

    private val refreshHoldMs: Long = CheckedStore.REFRESH_BOUND_MS

    private val refreshBoundMs: Long = CheckedStore.REFRESH_BOUND_MS

    internal fun autoRefreshDue(id: Long?): Boolean =
        flights.requests.due(id) { walletId ->
            _sync?.refreshDue(walletId) ?: CheckedStore.silentRefreshDue(
                checked.times.value[walletId], clock())
        }

    internal fun shown(id: Long) {
        syncWallets()
        val address = accounts.addressOf(id) ?: return
        flights.requests.show(id, engineClock, { checked.times.value[id] }, {
            id !in accounts.removedIds && accounts._walletList.value.any { it.id == id && !it.hidden && it.address == address }
        }, { history.shown(id, address) }) { lead ->
            syncWallets()
            sync.automatic(id, lead)
        }
    }

    internal fun silentRefresh(id: Long) {
        PassRegistration.visible(id, accounts._wallet.value?.id) {
            val address = accounts.addressOf(id) ?: return@visible
            flights.requests.swipe(id, {
                val current = accounts._wallet.value
                current?.id == id && current.address == address && id !in accounts.removedIds
            }) { lead ->
                history.requestSwipeCatchUp(id)
                syncWallets()
                sync.automatic(id, lead)
            }
        }
    }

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
        runCatching { notifier.run() }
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
