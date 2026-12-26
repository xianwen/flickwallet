package app.flickwallet.model

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.store.Store
import app.flickwallet.data.sync.SyncEngine

import app.flickwallet.data.price.PriceQuote
import app.flickwallet.data.price.PriceService
import app.flickwallet.data.send.FeeEstimate
internal class Market(
    private val scope: CoroutineScope,
    private val storeOf: () -> Store,
    private val net: EthNetwork,
    private val syncOf: () -> SyncEngine,
    private val accounts: AccountSession,
    private val foreground: StateFlow<Boolean>,
) {
    private val store: Store get() = storeOf()
    private val sync: SyncEngine get() = syncOf()

    private val _fees = MutableStateFlow<FeeEstimate?>(null)
    val fees: StateFlow<FeeEstimate?> = _fees
    private var feeJob: kotlinx.coroutines.Job? = null

    internal fun startFees() {
        if (feeJob?.isActive == true) return
        feeJob = scope.launch(Dispatchers.IO) {
            if (_fees.value == null) _fees.value = FeeEstimate.decode(runCatching { accounts.repo.meta(META_FEES) }.getOrNull())
            while (foreground.value) {
                runCatching {
                    val history = sync.feeHistory()
                    val e = FeeEstimate.of(history, System.currentTimeMillis())
                    _fees.value = e
                    accounts.repo.putMeta(META_FEES, e.encode())
                }
                delay(FEE_REFRESH_MS)
            }
        }
    }

    val prices: PriceService by lazy {
        PriceService(
            store, net,
            chainlink = { feed ->
                val r = sync.priceFeed(feed) ?: throw IllegalStateException("bad answer")
                if (System.currentTimeMillis() / 1000 - r.updatedAtSec > AppModel.CHAINLINK_MAX_AGE_SEC) throw IllegalStateException("old answer")
                PriceQuote(r.answer, r.updatedAtSec)
            },
            showUsd = net.showUsd,
            routesOverride = { DebugEndpoints.priceRoutes(it) },
        )
    }

    suspend fun probePriceSources() = kotlinx.coroutines.coroutineScope {
        prices.sources.map { s -> launch { runCatching { prices.probe(s.name) } } }.forEach { it.join() }
    }

    suspend fun pricesSavedAtMs(): Long? = prices.savedAtMs()

    val pricesSavedAt: StateFlow<Long?> by lazy {
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        prices.observeRows().mapLatest { runCatching { prices.savedAtMs() }.getOrNull() }
            .flowOn(Dispatchers.IO)
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    }

    fun refreshPrices(): kotlinx.coroutines.Deferred<Unit> = scope.async(Dispatchers.IO) { runCatching { prices.refresh() }; Unit }

    private var pricePoll: Job? = null

    internal fun startPricePoll() {
        if (pricePoll?.isActive == true) return
        pricePoll = scope.launch {
            while (true) {
                refreshPrices().await()
                delay(AppModel.PRICE_POLL_MS)
            }
        }
    }

    internal fun stopPricePoll() {
        pricePoll?.cancel()
        pricePoll = null
    }
}
