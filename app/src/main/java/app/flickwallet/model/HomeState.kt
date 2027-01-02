package app.flickwallet.model

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.flickwallet.core.ChainKind
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.snapshot.UiSnapshot
import app.flickwallet.data.store.Store

import app.flickwallet.data.format.AssetDisplay
import app.flickwallet.data.format.AssetLine
import app.flickwallet.data.health.ChainHealth
import app.flickwallet.data.live.CheckedStore
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.price.PricePair
import app.flickwallet.data.price.UsdPrices
import app.flickwallet.data.store.AssetPrefs
import app.flickwallet.data.store.AssetSort
import app.flickwallet.data.store.BalanceRow
import app.flickwallet.data.store.PriceRow
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.WalletEntry
private const val SNAPSHOT_WINDOW = 6

internal fun snapshotLine(row: app.flickwallet.data.format.AssetLine): UiSnapshot.AssetLine =
    UiSnapshot.AssetLine(row.name, row.amount, row.usd, row.inFlight, row.asset, row.underOneUntilMs, row.amountKind)

internal fun polledHistory(failing: Boolean, historyOnly: Boolean, goodMs: Long?, rateLimited: Boolean = false): HistoryRead = when {
    failing && (historyOnly || goodMs == null) -> if (rateLimited) HistoryRead.LOADING else HistoryRead.FAILED
    goodMs != null -> HistoryRead.READ
    else -> HistoryRead.LOADING
}

internal const val BTC_RATE_LIMITED_TRIES = 3

internal fun btcRateLimitWait(read: app.flickwallet.data.sync.ChainReadState?): Boolean =
    read?.result == app.flickwallet.data.sync.ReadResult.RATE_LIMITED && read.failures < BTC_RATE_LIMITED_TRIES

internal class HomeState(
    private val scope: CoroutineScope,
    private val net: EthNetwork,
    private val prefsOf: () -> SharedPreferences,
    private val storeOf: () -> Store,
    private val accounts: AccountSession,
    private val checked: CheckedStore,
    private val market: Market,
    private val liveSync: LiveSync,
    private val hist: HistoryCoordinator,
    private val device: DeviceState,
    private val btcw: BtcWiring,
    private val tronw: TronWiring,
    private val solw: SolanaWiring,
    private val keys: WalletKeys,
    private val hosts: HostHealthHub,
    private val bnbReads: StateFlow<Map<Long, app.flickwallet.data.sync.ChainReadState>>,
) {
    private val prefs: SharedPreferences get() = prefsOf()
    private val store: Store get() = storeOf()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val ticks = device._foreground.flatMapLatest { fg ->
        flow {
            emit(System.currentTimeMillis())
            while (fg) {
                delay(5_000)
                emit(System.currentTimeMillis())
            }
        }
    }

    private val homeCache = java.util.concurrent.ConcurrentHashMap<Long, HomeUi>()

    private val snapshotCache = java.util.concurrent.ConcurrentHashMap<Long, UiSnapshot>()

    private val _activeSnapshot = MutableStateFlow<UiSnapshot?>(null)
    val activeSnapshot: StateFlow<UiSnapshot?> = _activeSnapshot

    @OptIn(ExperimentalCoroutinesApi::class)
    val home: StateFlow<HomeUi?> by lazy {
        accounts._wallet.filterNotNull().map { Triple(it.id, it.address, it.gen) }.distinctUntilChanged().flatMapLatest { (id, address, gen) ->
            homeFlow(id, address, gen).let { f -> kotlinx.coroutines.flow.flow<HomeUi?> { emit(cachedHome(id, gen)); emitAll(f) } }
        }.stateIn(scope, SharingStarted.Eagerly, null)
    }

    fun homeOf(id: Long, address: String?, gen: Long): kotlinx.coroutines.flow.Flow<HomeUi> = homeFlow(id, address, gen).flowOn(Dispatchers.Default)

    private fun homeFlow(id: Long, address: String?, gen: Long): kotlinx.coroutines.flow.Flow<HomeUi> {
        val r = accounts.repoFor(id, address)
        val watched = accounts._walletList.value.firstOrNull { it.id == id }?.takeIf { it.watch }?.target?.chain
        val inputs = combine(r.observeBalances(), r.observeActivity(), market.prices.observeRows(), chainInputsOf(id, btcw, tronw, solw), combine(assetPrefs.observe(), checkedOf(id), ::Pair)) { b, a, p, chains, (so, _) ->
            HomeInputs(b, a, p, so, chains)
        }
        val keysOk = accounts._walletList.map { l -> l.firstOrNull { it.id == id }?.keyMismatch != true }.distinctUntilChanged()
        val keyGone = combine(keys._keyInvalidated, accounts._wallet) { gone, w -> gone && w?.id == id }.distinctUntilChanged()
        return combine(combine(inputs, statusOf(id), keysOk, keyGone, ::HomeJoin), liveSync._refresh, ticks) { (inp, verdict, ok, gone), marks, now ->
            var reported = false
            try {
                homeBuildGateForTest?.invoke(id, gen)
                buildHome(inp.balances, inp.activity, inp.prices, id in marks.refreshing, now, inp.sort, inp.chains, verdict, keysOk = ok, keyGone = gone, watched = watched).copy(walletId = id, walletGen = gen)
                    .also { h ->
                        val kept = accounts.ifShown(id, gen) { homeCache[id] = h } != null
                        reported = true
                        homeBuildDoneForTest?.invoke(id, gen, kept)
                    }
            } finally {
                if (!reported) homeBuildDoneForTest?.invoke(id, gen, false)
            }
        }
    }

    private fun checkedOf(id: Long) = combine(checked.times, checked.ready) { t, ready -> ready to t[id] }
        .filter { it.first }.map { it.second }.distinctUntilChanged()

    fun cachedHome(id: Long, gen: Long): HomeUi? = accounts.ifShown(id, gen) { homeCache[id]?.takeIf { it.walletGen == gen } }

    fun factsOf(id: Long): kotlinx.coroutines.flow.Flow<Map<ChainKind, ChainFacts>> {
        val reads = combine(btcw.btcReads, tronw.reads, solw.reads, liveSync.ethReads, bnbReads) { b, t, s, e, n ->
            mapOf(ChainKind.BTC to b[id], ChainKind.TRON to t[id], ChainKind.SOLANA to s[id], ChainKind.ETH to e[id], ChainKind.BNB to n[id])
        }
        val ethHistory = hist.historyOf.map { h -> if (DebugEndpoints.historyEnabled()) WalletHistory.readOf(h[id]) else HistoryRead.READ }.distinctUntilChanged()
        val hostsOf = { h: Map<ChainKind, ChainHealth<ChainKind>>, c: ChainKind -> h[c] ?: ServerList.health(ServerList.ChainGroup(c, emptyList())) }
        return combine(combine(liveSync._refresh, ethHistory, ::Pair), checked.times, reads, chainInputsOf(id, btcw, tronw, solw), hosts.health) { (marks, eth), goodReads, r, chains, health ->
            val ethRead = r[ChainKind.ETH]
            val bnb = r[ChainKind.BNB]
            val bnbFacts = if (net.network == app.flickwallet.core.Network.MAINNET)
                mapOf(ChainKind.BNB to ChainFacts(hostsOf(health, ChainKind.BNB), bnb?.goodAtMs,
                    marks.chainPending(id, ChainKind.BNB), readFailed = bnb?.failingSinceElapsedMs != null && !bnb.historyOnly,
                    history = polledHistory(bnb?.failingSinceElapsedMs != null, bnb?.historyOnly == true, bnb?.goodAtMs, false)))
                else emptyMap()
            mapOf(ChainKind.ETH to ChainFacts(hostsOf(health, ChainKind.ETH), goodReads[id], id in marks.ethPending,
                readFailed = ethRead?.failingSinceElapsedMs != null && !ethRead.historyOnly, history = eth)) + bnbFacts +
                chains.filter { it.address != null }.associate { c ->
                    val read = r[c.chain]
                    val good = listOfNotNull(read?.goodAtMs, c.savedReadAtMs).maxOrNull()
                    c.chain to ChainFacts(
                        hostsOf(health, c.chain),
                        good,
                        marks.chainPending(id, c.chain),
                        readFailed = read?.failingSinceElapsedMs != null && !read.historyOnly,
                        history = polledHistory(read?.failingSinceElapsedMs != null, read?.historyOnly == true, good, c.chain == ChainKind.BTC && btcRateLimitWait(read)),
                    )
                }
        }
    }

    fun statusOf(id: Long): kotlinx.coroutines.flow.Flow<WalletVerdict> =
        combine(factsOf(id), device._online) { facts, online ->
            WalletVerdict(id, online, facts.values.map { f -> StatusReducer.verdict(f, online) })
        }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    val status: StateFlow<WalletVerdict?> by lazy {
        accounts._wallet.map { it?.id }.distinctUntilChanged().flatMapLatest { id -> if (id == null) kotlinx.coroutines.flow.flowOf(null) else statusOf(id) }
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.Eagerly, null)
    }

    private fun buildHome(
        balances: Map<AssetId, BalanceRow>,
        activity: List<TxRow>,
        prices: Map<PricePair, PriceRow?>,
        refreshing: Boolean,
        now: Long,
        sort: AssetSort.Pref = AssetSort.Pref.DEFAULT,
        chains: List<ChainInputs> = emptyList(),
        verdict: WalletVerdict,
        keysOk: Boolean = true,
        keyGone: Boolean = false,
        watched: ChainKind? = null,
    ): HomeUi {
        val assets = if (watched != null) AssetId.of(net, listOf(watched)) else AssetId.of(net, listOf(ChainKind.ETH, ChainKind.BNB) + chains.filter { it.lines }.map { it.chain })
        val allBalances = chains.fold(balances) { all, c -> all + c.balances }
        val receiving = chains.fold(emptyMap<AssetId, java.math.BigInteger>()) { all, c -> all + c.receiving }
        val unread = chains.flatMapTo(HashSet()) { it.unread(assets) }
        assets.filterTo(unread) { it.chain == ChainKind.BNB && it !in allBalances }
        val readFailed = assets.filterTo(HashSet()) { a ->
            val v = verdict.of(a.chain)
            v?.readFailed == true || v?.net == Net.FAILED || !verdict.online
        }
        val built = HomeFormat.build(assets, allBalances, prices, activity + chains.flatMap { it.activity }, net.showUsd, now, receiving, unread, readFailed, usdSymbol = UsdText.symbol, words = AppFormatWords.current)
        val usd = UsdPrices.of(prices, now).let { if (net.showUsd) it else it.stableOnly() }
        val view = built.copy(rows = sortedRows(built.rows, sort, usd))
        val reason = when {
            !keysOk -> SendReason.KEYS_DIFFER
            keyGone -> if (keys._stranded.value) SendReason.KEY_OLD_PIN else SendReason.KEY_CHANGED
            view.loading -> SendReason.LOADING
            view.allZero -> SendReason.NO_BALANCE
            else -> null
        }
        return HomeUi(
            view = view,
            refreshing = refreshing,
            sendReason = reason,
            prices = usd,
            pref = sort,
        )
    }

    private data class HomeJoin(val inp: HomeInputs, val verdict: WalletVerdict, val ok: Boolean, val gone: Boolean)

    private data class HomeInputs(
        val balances: Map<AssetId, BalanceRow>,
        val activity: List<TxRow>,
        val prices: Map<PricePair, PriceRow?>,
        val sort: AssetSort.Pref,
        val chains: List<ChainInputs>,
    )

    private fun sortedRows(rows: List<AssetLine>, sort: AssetSort.Pref, prices: UsdPrices) =
        AssetSort.sort(rows, sort) { line ->
            AssetSort.Item.of(line.asset, line.name, Money.toDecimal(line.spendable, line.unit), prices)
        }

    private val _display by lazy {
        MutableStateFlow(
            AssetId.all(net).map { it.token }.distinct().associateWith { a ->
                AssetDisplay.decode(a, displayPref(a))
            },
        )
    }
    val display: StateFlow<Map<AssetId, AssetDisplay>> get() = _display

    private fun displayPref(a: AssetId): String? {
        val key = AssetDisplay.key(a)
        prefs.getString(key, null)?.let { return it }
        val old = AssetDisplay.legacyKey(a) ?: return null
        val v = prefs.getString(old, null) ?: return null
        prefs.edit { putString(key, v); remove(old) }
        return v
    }

    fun setDisplay(asset: AssetId, d: AssetDisplay) {
        val token = asset.token
        _display.value = _display.value + (token to d)
        val key = AssetDisplay.key(token)
        prefs.edit { putString(key, d.encode()) }
        scope.launch { runCatching { accounts.repo.putMeta(key, d.encode()) } }
    }

    private val assetPrefs by lazy { AssetPrefs(store) { accounts.activeId } }

    val assetSort: StateFlow<AssetSort.Pref?> by lazy {
        assetPrefs.observe().stateIn(scope, SharingStarted.Eagerly, null)
    }

    fun updateAssetSort(change: (AssetSort.Pref) -> AssetSort.Pref) {
        scope.launch { runCatching { assetPrefs.update(change) } }
    }

    @OptIn(FlowPreview::class)
    internal fun snapshotOf(h: HomeUi): UiSnapshot {
        val e = accounts._walletList.value.firstOrNull { it.id == h.walletId }
        val shownWallet = e?.let { AccountNames.Names(accounts._walletList.value, accounts.walletGroups.value).walletShownFor(it) }
        return UiSnapshot(
            total = h.view.total,
            checked = "",
            checkedMs = checked.times.value[h.walletId] ?: 0L,
            assets = h.view.rows.map(::snapshotLine),
            totalLabel = h.view.totalLabel,
            name = e?.name ?: "",
            address = e?.address ?: "",
            nameN = e?.nameN ?: -1,
            wallet = shownWallet?.name ?: "",
            walletN = shownWallet?.nameN ?: -1,
        )
    }

    fun startSnapshotWriter() {
        scope.launch(snapshotWriterDispatcherForTest ?: kotlin.coroutines.EmptyCoroutineContext) {
            home.filterNotNull().map { Triple(it.walletId, it.walletGen, snapshotOf(it)) }
                .distinctUntilChanged { a, b -> a.first == b.first && a.second == b.second && a.third.copy(checked = "", checkedMs = 0) == b.third.copy(checked = "", checkedMs = 0) }
                .debounce(2_000).collect { (id, gen, snap) -> runCatching { accounts.saveSnapshot(id, gen, snap) } }
        }
    }

    @Volatile internal var homeBuildGateForTest: (suspend (id: Long, gen: Long) -> Unit)? = null

    @Volatile internal var homeBuildDoneForTest: ((id: Long, gen: Long, kept: Boolean) -> Unit)? = null

    @Volatile internal var snapshotWriterDispatcherForTest: kotlinx.coroutines.CoroutineDispatcher? = null

    @Volatile internal var snapshotShowGateForTest: (suspend (id: Long) -> Unit)? = null

    @Volatile internal var prefetchReadGateForTest: (suspend (id: Long) -> Unit)? = null

    @Volatile internal var prefetchStepDoneForTest: ((id: Long, kept: Boolean) -> Unit)? = null

    @Volatile internal var snapshotStepDoneForTest: ((id: Long, kept: Boolean) -> Unit)? = null

    internal fun showCachedSnapshot(e: WalletEntry) {
        _activeSnapshot.value = snapshotCache[e.id]
        if (_activeSnapshot.value == null) {
            scope.launch(Dispatchers.IO) {
                val s = accounts.snapshotFor(e.id).read() ?: return@launch
                snapshotShowGateForTest?.invoke(e.id)
                withContext(Dispatchers.Main) {
                    val kept = accounts.whileShown(e) {
                        snapshotCache[e.id] = s
                        if (accounts._wallet.value?.id == e.id) _activeSnapshot.value = s
                    } != null
                    snapshotStepDoneForTest?.invoke(e.id, kept)
                }
            }
        }
    }

    fun cachedSnapshot(id: Long): UiSnapshot? = snapshotCache[id]

    fun prefetchSnapshots() {
        scope.launch(Dispatchers.IO) {
            val list = accounts._walletList.value
            val activeId = accounts._wallet.value?.id
            val active = list.indexOfFirst { it.id == activeId }.coerceAtLeast(0)
            val near = ((active - SNAPSHOT_WINDOW).coerceAtLeast(0)..(active + SNAPSHOT_WINDOW).coerceAtMost(list.lastIndex))
                .mapNotNull { list.getOrNull(it) }.filter { it.id != activeId }
            near.forEach { e ->
                if (!snapshotCache.containsKey(e.id)) accounts.snapshotFor(e.id).read()?.let { s ->
                    prefetchReadGateForTest?.invoke(e.id)
                    val kept = accounts.whileShown(e) { snapshotCache[e.id] = s } != null
                    prefetchStepDoneForTest?.invoke(e.id, kept)
                }
            }
            val keep = near.mapTo(HashSet()) { it.id }.apply { activeId?.let { add(it) } }
            snapshotCache.keys.retainAll { it in keep }
        }
    }

    val sheetRows: StateFlow<List<SheetRow>> by lazy {
        combine(accounts._walletList, accounts._wallet, accounts.wallets.observeTotals(), store.priceChanges()) { list, w, totals, _ -> Triple(list, w, totals) }
            .map { (list, w, totals) ->
                WalletSheet.rows(list, w?.id, totals, market.prices.currentRows(), net, System.currentTimeMillis())
            }
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())
    }

    val sheetItems: StateFlow<List<WalletSheet.Item>> by lazy {
        combine(sheetRows, accounts._walletList, accounts.walletGroups) { rows, list, gs -> WalletSheet.items(rows, list, gs) }
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())
    }

    val groupsNow: StateFlow<List<app.flickwallet.data.store.WalletGroup>> get() = accounts.walletGroups

    val editItems: StateFlow<List<WalletSheet.EditItem>> by lazy {
        combine(sheetRows, accounts._walletList, accounts.walletGroups, accounts.groups.observeRemovable()) { rows, list, gs, removable ->
            WalletSheet.editItems(rows, list, gs, removable)
        }
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())
    }

    fun forgetHome(id: Long) {
        homeCache.remove(id)
    }

    fun forgetSnapshot(id: Long) {
        snapshotCache.remove(id)
    }

    fun clearHomes() {
        homeCache.clear()
    }

    fun clearSnapshots() {
        snapshotCache.clear()
        _activeSnapshot.value = null
    }
}
