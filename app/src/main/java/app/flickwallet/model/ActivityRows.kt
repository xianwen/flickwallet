package app.flickwallet.model

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.store.TxRow

import app.flickwallet.data.format.AmountUsd
import app.flickwallet.data.format.Unsent
import app.flickwallet.data.format.VisibleRows
import app.flickwallet.data.live.CheckedStore
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.price.UsdPrices
import app.flickwallet.data.store.ActivityRows as StoreActivityRows
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletRules
internal class ActivityRows(
    private val scope: CoroutineScope,
    private val net: EthNetwork,
    private val accounts: AccountSession,
    private val checked: CheckedStore,
    private val market: Market,
    private val liveSync: LiveSync,
    private val btcw: BtcWiring,
    private val tronw: TronWiring,
    private val solw: SolanaWiring,
    private val homeState: HomeState,
) {
    fun recentOf(id: Long, address: String?): kotlinx.coroutines.flow.Flow<List<RowUi>> =
        recentRows(id, address).distinctUntilChanged().flowOn(Dispatchers.Default)

    private fun recentRows(id: Long, address: String?): kotlinx.coroutines.flow.Flow<List<RowUi>> {
        val r = accounts.repoFor(id, address)
        val eth = if (address == null) kotlinx.coroutines.flow.flowOf(emptyList()) else combine(r.observeRecent(RECENT_READ), r.observeActivityRows(), liveSync.head, minutes, combine(checkedMsOf(id), ownNames, rowUsd, ::Triple)) { rows, view, h, now, (checked, nameOf, usd) ->
            val info = VisibleRows.info(view.rows, checked)
            rows.map { it to RowUi.of(it, h, now, info[it.id], Unsent.of(it, view.withPeers), nameOf, usd) }
        }
        return combine(eth, chainInputsOf(id, btcw, tronw, solw), btcw.btcTip, minutes, combine(ownNames, rowUsd, ::Pair)) { e, chains, tip, now, (nameOf, usd) ->
            val chainRows = chains.flatMap { c -> c.activity.filter { it.listed }.map { it to c.rowUi(it, tip, now, nameOf, usd) } }
            RowUi.ordered((e + chainRows).sortedWith(NEWEST_FIRST).map { it.second }).let { rows -> rows.take(maxOf(RECENT_ROWS, rows.count { it.group == RowUi.PENDING })) }
        }
    }

    val amountUsd: StateFlow<AmountUsd.Inputs> by lazy {
        savedUsd.filterNotNull()
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, savedUsd.value ?: AmountUsd.Inputs(net.showUsd, homeState.display.value, read = false, usdSymbol = UsdText.symbol))
    }

    val savedUsd: StateFlow<AmountUsd.Inputs?> by lazy {
        combine(market.prices.observeRows(), homeState.display, minutes) { rows, d, now ->
            AmountUsd.Inputs(net.showUsd, d, UsdPrices.of(rows, now), usdSymbol = UsdText.symbol)
        }.distinctUntilChanged()
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    }

    internal val rowUsd: kotlinx.coroutines.flow.Flow<AmountUsd.Inputs> get() = savedUsd.filterNotNull()

    private val ownNames: kotlinx.coroutines.flow.Flow<(String) -> String?>
        get() = combine(accounts.walletList, accounts.walletGroups, btcw.own) { list, groups, btc -> AccountNames.Names(list, groups).let { n -> { a: String -> n.at(a, btc) } } }

    @OptIn(ExperimentalCoroutinesApi::class)
    val activityRows: StateFlow<StoreActivityRows> by lazy {
        accounts._wallet.filterNotNull().map { it.id to it.address }.distinctUntilChanged()
            .flatMapLatest { (id, a) -> accounts.repoFor(id, a).observeActivityRows() }
            .stateIn(scope, SharingStarted.Eagerly, StoreActivityRows())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun transaction(id: Long): kotlinx.coroutines.flow.Flow<TxRow?> =
        accounts._wallet.filterNotNull().map { it.id to it.address }.distinctUntilChanged()
            .flatMapLatest { (w, a) -> accounts.repoFor(w, a).observeTransaction(id) }

    val activity: StateFlow<List<TxRow>> by lazy {
        activityRows.map { it.rows }.stateIn(scope, SharingStarted.Eagerly, activityRows.value.rows)
    }

    val checkedMs: StateFlow<Long?> by lazy { combine(accounts._wallet, checked.times) { w, t -> w?.id?.let(t::get) }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null) }

    private fun checkedMsOf(id: Long) = checked.times.map { it[id] }.distinctUntilChanged()

    private val minutes = flow {
        while (true) {
            val now = System.currentTimeMillis()
            emit(now)
            delay(60_000 - now % 60_000)
        }
    }

    private val lastRows = java.util.concurrent.ConcurrentHashMap<Pair<Long, AssetId?>, ActivityList>()

    fun lastRowsOf(asset: AssetId?): ActivityList =
        accounts._wallet.value?.id?.let { lastRows[it to asset] } ?: ActivityList.EMPTY

    fun assetRows(asset: AssetId?): kotlinx.coroutines.flow.Flow<ActivityList> =
        assetRowsLive(asset).onEach { (id, rows) -> lastRows[id to asset] = rows }.map { it.second }

    val activityAll: StateFlow<Pair<Long, ActivityList>?> by lazy {
        assetRowsLive(null).onEach { (id, rows) -> lastRows[id to null] = rows }
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun assetRowsLive(asset: AssetId?): kotlinx.coroutines.flow.Flow<Pair<Long, ActivityList>> =
        accounts._wallet.filterNotNull().map { it.id to it.address }.distinctUntilChanged().flatMapLatest { (id, a) ->
            val eth = combine(accounts.repoFor(id, a).observeActivityRows(), liveSync.head, minutes, checkedMsOf(id), combine(ownNames, rowUsd, ::Pair)) { view, h, now, checked, (nameOf, usd) ->
                val all = view.rows
                val info = VisibleRows.info(all, checked)
                fun ui(t: TxRow) = t to RowUi.of(t, h, now, info[t.id], Unsent.of(t, view.withPeers), nameOf, usd)
                val listed = VisibleRows.of(all).filter { !(it.direction == Direction.IN && it.amount.signum() == 0) }
                val pairs = if (asset == null) emptyMap() else TxPairs.partners(listed)
                val shown = if (asset == null) listed.map(::ui)
                    else TxPairs.merge(listed.filter { t -> AssetPages.covers(asset, t.asset) || pairs[t.id]?.let { AssetPages.covers(asset, it.asset) } == true }.map(::ui), asset)
                        .filter { AssetPages.covers(asset, it.first.asset) }
                val hidden = view.hidden.filter { (asset == null || AssetPages.covers(asset, it.row.asset)) && !(it.row.direction == Direction.IN && it.row.amount.signum() == 0) }.map { it.row to ActivityItems.hiddenRow(RowUi.of(it.row, h, now, nameOf = nameOf, usd = usd), spam = it.reason.spam) }
                shown to hidden
            }
            combine(eth, chainInputsOf(id, btcw, tronw, solw), btcw.btcTip, minutes, combine(ownNames, rowUsd, ::Pair)) { (e, eHidden), chains, tip, now, (nameOf, usd) ->
                val only = asset
                fun TxRow.on() = listed && (only == null || AssetPages.covers(only, this.asset))
                val chainRows = chains.flatMap { c -> c.activity.filter { it.on() }.map { it to c.rowUi(it, tip, now, nameOf, usd) } }
                val rows = RowUi.ordered((e + chainRows).sortedWith(NEWEST_FIRST).map { it.second })
                val chainHidden = chains.flatMap { c -> c.hidden.filter { it.on() }.map { it to ActivityItems.hiddenRow(c.rowUi(it, tip, now, nameOf, usd), spam = it.id !in c.notSpam) } }
                val hidden = (eHidden + chainHidden).sortedWith(NEWEST_FIRST).map { it.second }
                ActivityList(rows, hidden, ActivityItems.build(rows, hidden, now))
            }.map { id to it }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    @OptIn(ExperimentalCoroutinesApi::class)
    val recent: StateFlow<Pair<Long, List<RowUi>>?> by lazy {
        accounts._wallet.filterNotNull().map { it.id to it.address }.distinctUntilChanged().flatMapLatest { (id, a) ->
            recentRows(id, a).map { id to it }
                .let { f -> kotlinx.coroutines.flow.flow<Pair<Long, List<RowUi>>?> { emit(null); emitAll(f) } }
        }.distinctUntilChanged().flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.Eagerly, null)
    }

    fun forget(id: Long) {
        lastRows.keys.removeIf { it.first == id }
    }

    fun clear() {
        lastRows.clear()
    }
}

private val NEWEST_FIRST = compareByDescending<Pair<TxRow, RowUi>> { it.first.at }.thenByDescending { it.first.id }
