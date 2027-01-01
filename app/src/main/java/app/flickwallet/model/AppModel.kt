package app.flickwallet.model

import app.flickwallet.nav.openRekey
import app.flickwallet.nav.openImport
import app.flickwallet.data.diag.Diag
import app.flickwallet.R
import app.flickwallet.data.health.HostState

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.data.rpc.Clock
import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import app.flickwallet.core.NoticeRules
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.flickwallet.BuildConfig
import app.flickwallet.data.update.UpdateFeed
import app.flickwallet.FlickApp
import app.flickwallet.Startup
import app.flickwallet.auth.Auth
import app.flickwallet.core.FlickCore
import app.flickwallet.core.WalletNaming
import app.flickwallet.data.store.WatchAdd
import app.flickwallet.core.Network
import app.flickwallet.core.WalletSecret
import app.flickwallet.core.security.KeyVault
import app.flickwallet.data.eth.EthReads
import app.flickwallet.data.eth.ScannedAccount
import app.flickwallet.data.live.PendingJobs
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.net.ResumeGrace
import app.flickwallet.data.sync.ReadSeat
import app.flickwallet.data.sync.SyncEngine
import app.flickwallet.data.snapshot.UiSnapshot
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.WalletRepository
import app.flickwallet.data.store.WalletRules

import app.flickwallet.AppScreens
import app.flickwallet.LocalPull
import app.flickwallet.core.ChainKind
import app.flickwallet.core.CoreFailure
import app.flickwallet.core.security.VaultException
import app.flickwallet.core.security.VaultKey
import app.flickwallet.data.btc.BtcNetwork
import app.flickwallet.data.btc.BtcRequestGate
import app.flickwallet.data.btc.BtcServerRole
import app.flickwallet.data.btc.BtcServers
import app.flickwallet.data.btc.BtcSync
import app.flickwallet.data.chain.ChainKeyStore
import app.flickwallet.data.chain.ChainRegistry
import app.flickwallet.data.chain.ChainRuntime
import app.flickwallet.data.chain.tron.TronSync
import app.flickwallet.data.format.AmountUsd
import app.flickwallet.data.format.AssetDisplay
import app.flickwallet.data.history.HistoryBackfill
import app.flickwallet.data.history.HistoryJobs
import app.flickwallet.data.history.HistorySource
import app.flickwallet.data.live.CheckedStore
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.EndpointConfig
import app.flickwallet.data.model.EndpointKind
import app.flickwallet.data.model.TronNetwork
import app.flickwallet.data.price.PriceService
import app.flickwallet.data.send.FeeEstimate
import app.flickwallet.data.store.ActivityRows as StoreActivityRows
import app.flickwallet.data.store.AssetSort
import app.flickwallet.data.store.Counterparty
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletGroup
import app.flickwallet.data.store.WalletGroups
import app.flickwallet.data.store.Wallets
import app.flickwallet.data.sync.BnbChainSync
import app.flickwallet.data.sync.BnbSession
import app.flickwallet.data.sync.BtcChainSync
import app.flickwallet.data.sync.SyncJobs
import app.flickwallet.installation.ScreenInput
import app.flickwallet.model.chainInputsOf as modelChainInputsOf
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.nav.StartState
import app.flickwallet.notify.TxNotifier
class AppModel private constructor(val app: FlickApp, private val database: Lazy<Store.Launch>) {
    companion object {
        internal fun start(root: FlickApp.Start) = AppModel(root.app, root.database)


        const val BTC_READY = "btc_ready"

        internal const val KEY_CHECK_DELAY_MS = 2_000L
        private const val CONFIRMED_SNACK_MS = 4_000

        const val SOLANA_READY = "solana_ready"
        const val TRON_READY = "tron_ready"

        const val VAULT_ROWS_CHECKED = "vault_rows_checked"

        const val PRICE_POLL_MS = 60_000L

        const val CHAINLINK_MAX_AGE_SEC = 2 * 3_600L
    }

    private val work = kotlinx.coroutines.SupervisorJob(app.scope.coroutineContext[Job])
    private val scope = CoroutineScope(app.scope.coroutineContext + work)

    private val switchWork = java.util.concurrent.atomic.AtomicInteger()
    private val switchWorkEnded = java.util.concurrent.atomic.AtomicLong()

    val net: EthNetwork = EthNetwork.of(DebugEndpoints.network(if (BuildConfig.MAINNET) Network.MAINNET else Network.TESTNET))
        .let { n -> DebugEndpoints.testUsdt()?.takeIf { n.usdt == null }?.let { n.copy(usdt = it) } ?: n }
        .let { n -> if (DebugEndpoints.showUsd() && !n.showUsd) n.copy(showUsd = true) else n }
    val coreNetwork: Network = net.network

    val addressBook: AddressBookModel by lazy { AddressBookModel(this, store) }
    private val prefs: SharedPreferences by lazy { app.getSharedPreferences(FlickApp.PREFS, Context.MODE_PRIVATE) }

    val store: Store get() = database.value.store

    val notifier by lazy {
        TxNotifier(
            app,
            store = { store },
            walletName = { id -> namesNow().of(id) },
            screen = ::noticeScreen,
            onConfirmed = ::confirmedArrived,
            progressHead = { chain -> when (chain) {
                ChainKind.BTC -> btcTip.value
                ChainKind.ETH -> head.value
                else -> null
            } },
        )
    }

    private fun noticeScreen(): NoticeRules.Screen = when {
        !device._foreground.value -> NoticeRules.Screen.BACKGROUND
        _locked.value -> NoticeRules.Screen.LOCKED
        else -> NoticeRules.Screen.VISIBLE
    }

    private val _confirmedSnack = MutableStateFlow<Int?>(null)
    val confirmedSnack: StateFlow<Int?> = _confirmedSnack
    private var confirmedTimer: Job? = null
    private val confirmedLock = Any()

    private fun confirmedArrived(count: Int) {
        if (noticeScreen() != NoticeRules.Screen.VISIBLE) return
        synchronized(confirmedLock) {
            _confirmedSnack.value = NoticeRules.snackCount(_confirmedSnack.value ?: 0, count)
            confirmedTimer?.cancel()
            confirmedTimer = scope.launch {
                kotlinx.coroutines.delay(confirmedTimeoutMs())
                synchronized(confirmedLock) { _confirmedSnack.value = null }
            }
        }
    }

    fun dismissConfirmed() = synchronized(confirmedLock) {
        confirmedTimer?.cancel()
        confirmedTimer = null
        _confirmedSnack.value = null
    }

    private fun confirmedTimeoutMs(): Long = runCatching {
        app.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
            .getRecommendedTimeoutMillis(CONFIRMED_SNACK_MS, android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT)
    }.getOrDefault(CONFIRMED_SNACK_MS).toLong()

    val checked: CheckedStore =
        CheckedStore().also { c ->
        val done = app.checkedTimesIfDone()
        if (done != null) {
            c.seed(done)
        } else {
            scope.launch(Dispatchers.IO) { app.checkedTimesBlocking()?.let { if (!c.loaded) c.seed(it) } }
        }
    }

    @Volatile private var clock: Clock = SessionClock
    private val wallTime: () -> Long = { clock.nowMs() }
    internal fun sendCheckTime() = wallTime()

    private val engineClock: Clock = object : Clock {
        override fun nowMs() = clock.nowMs()
        override fun monoMs() = clock.monoMs()
        override fun elapsedMs() = clock.elapsedMs()
    }

    private val auth = AuthGate()
    private val device = DeviceState(app)
    private val accounts: AccountSession = AccountSession(app, scope, { prefs }, { store }, coreNetwork, { notifier })
    internal val gate: KeyGate = KeyGate(app, accounts, auth).also { g ->
        auth.gateOf = { g }
        accounts.wipeKeys = { g.destroyAll() }
    }
    private val bnbSession = lazy {
        BnbSession(coreNetwork, accounts::repoFor, engineClock, DebugEndpoints.bnbEndpoints(BnbSession.defaults))
    }
    internal val bnb by bnbSession
    private val bnbMade = kotlinx.coroutines.flow.MutableStateFlow(false)
    private val bnbSyncLazy = lazy {
        BnbChainSync(bnb, { accounts.wallets.list() }, scope, engineClock, ReadSeat.of(database.value))
    }
    private val bnbSync get() = bnbSyncLazy.value
    private val bnbReads by lazy { readsWhenMade(bnbMade, scope) { bnbSync.reads } }
    internal val solw = SolanaWiring(scope, database, accounts, coreNetwork, { engineClock })
    val solanaAddresses get() = solw.addresses
    private val tronw: TronWiring = TronWiring(scope, database, accounts, coreNetwork, { engineClock })
    internal val btcw: BtcWiring = BtcWiring(scope, database, accounts, coreNetwork, { engineClock })

    private val keyFill: KeyFill = KeyFill(
        scope, accounts, auth, coreNetwork, { prefs }, { showRecovered(it) },
        onStored = { tronw.keysStored(); solw.keysStored() },
        refresh = { id -> registry.value.launchRefresh(scope, id) },
        keysStored = { chain, ids -> registry.value.keysStored(chain, ids) },
        readAll = { registry.value.launchReadAll(scope) },
        noteError = { id, why -> btcw.btcSync.noteError(id, "No Bitcoin key: $why") },
    )
    private val market: Market = Market(scope, { store }, net, { liveSync.sync }, accounts, device._foreground)

    private val updateFeed by lazy { UpdateFeed(debug = BuildConfig.DEBUG) }
    internal val updates = UpdateCheck(
        scope, { prefs }, BuildConfig.VERSION_NAME, wallTime, device.online,
        installer = { runCatching { app.packageManager.getInstallSourceInfo(app.packageName).installingPackageName }.getOrNull() },
        fetch = { DebugEndpoints.updateLatest { updateFeed.latest() } },
    )
    private val hist: HistoryCoordinator = HistoryCoordinator(scope, net, accounts, { liveSync.sync }, device, { loadWallet() }, { engineClock }, { chains }, { store }, { liveSync.syncWallets(build = false) })
    private val liveSync: LiveSync = LiveSync(scope, { java.io.File(app.noBackupFilesDir, "sync-dispatch") }, net, accounts, checked, { reads }, hist, market, btcw, { engineClock }, { notifier }, { loadWallet() }, { chains }, { ReadSeat.of(database.value) })

    private val chainsStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun launchRefresh(id: Long, manual: Boolean = true) = registry.value.launchRefreshRunning(scope, id, manual) { chains }

    internal val chains: ChainRegistry
        get() = registry.value.also { r ->
            if (chainsStarted.compareAndSet(false, true)) {
                tronw.onKeys = {
                    liveSync.syncWallets()
                    hist.tronKeysAvailable()
                    if (liveSync.liveStarted) r.startedOrNull(ChainKind.TRON)?.lifecycle?.onForeground()
                }
                solw.onKeys = {
                    liveSync.syncWallets()
                    if (liveSync.liveStarted) r.startedOrNull(ChainKind.SOLANA)?.lifecycle?.onForeground()
                }
                tronw.start()
                solw.start()
            }
        }

    private val registry: Lazy<ChainRegistry> = lazy {
        fun keys(kind: ChainKind) =
            ChainKeyStore { id -> accounts.groups.keys(id)[kind] }
        ChainRegistry(
            linkedMapOf(
                ChainKind.ETH to ChainRegistry.Entry(
                    lazy { ChainRuntime(ChainKind.ETH, liveSync.eth, keys(ChainKind.ETH), hist.ethHistory, hist.ethOlder) },
                    made = { liveSync.engineOrNull != null },
                ),
                ChainKind.BTC to ChainRegistry.Entry(
                    lazy { ChainRuntime(ChainKind.BTC, btcw.btcSync, keys(ChainKind.BTC)) },
                    made = { btcw.syncStarted },
                ),
                ChainKind.TRON to ChainRegistry.Entry(
                    lazy {
                        ChainRuntime(
                            ChainKind.TRON, tronw.tronSync, keys(ChainKind.TRON),
                            paged = tronw.history,
                        )
                    },
                    made = { tronw.syncStarted },
                    wanted = { tronw.hasKeys },
                ),
                ChainKind.SOLANA to ChainRegistry.Entry(
                    lazy {
                        ChainRuntime(
                            ChainKind.SOLANA, solw.solanaSync, keys(ChainKind.SOLANA),
                            paged = solw.reader.history,
                        )
                    },
                    made = { solw.syncStarted },
                    wanted = { solw.hasKeys },
                ),
            ).apply {
                if (coreNetwork == Network.MAINNET) put(ChainKind.BNB, ChainRegistry.Entry(lazy {
                    val sync = bnbSync.also { bnbMade.value = true }
                    ChainRuntime(ChainKind.BNB, sync, keys(ChainKind.BNB))
                }))
            },
        )
    }
    private val pool: AccountPool = AccountPool(accounts, auth, { liveSync.sync }, hist, { id, gen -> activateNew(id, gen) }, keyFill)
    private val keys: WalletKeys = WalletKeys(scope, accounts, auth, pool, coreNetwork)
    private val hostHealth = HostHealthHub(scope, engineClock, { registry.value.kinds }, ::serverGroup, ::probe, device._foreground, device._online)
    private val homeState: HomeState = HomeState(scope, net, { prefs }, { store }, accounts, checked, market, liveSync, hist, device, btcw, tronw, solw, keys, hostHealth, bnbReads)
    private val rows: ActivityRows = ActivityRows(scope, net, accounts, checked, market, liveSync, btcw, tronw, solw, homeState)
    private val sends: SendSessions = SendSessions(this, scope, accounts, liveSync)
    private val onboarding: WalletOnboarding = WalletOnboarding(
        accounts, auth, btcw, keyFill, hist, { liveSync.sync }, { store }, coreNetwork, { endpoints }, {}, { id, gen -> activateNew(id, gen) }, { device.online.value },
        pool = pool,
        scanAccounts = { list -> importCheck(list) },
        scope = scope,
        activateImported = { id, gen -> activateNew(id, gen, unlock = false) },
        wipeAll = { ownServers -> removal.wipeEverything(ownServers) },
        retireReplaced = { id -> removal.forgetReplaced(id) },
    )
    private val removal: AccountRemoval = AccountRemoval(app, { prefs }, { store }, accounts, liveSync, btcw, { registry.value }, hist, homeState, rows, checked, sends, { notifier }, { endpoints }, {}, { e, previous -> setActive(e, previous) }, { g -> importScan.noteRemoval(g) })

    val wallets: Wallets get() = accounts.wallets
    fun repoFor(id: Long, address: String? = null): WalletRepository = accounts.repoFor(id, address)
    val repo: ActiveWalletRows get() = accounts.activeRows()
    val reads: EthReads by lazy { EthReads(net) }
    fun vaultFor(id: Long): KeyVault = accounts.vaultFor(id)
    fun vaultById(vaultId: Long): KeyVault = accounts.vaultById(vaultId)
    val groups: WalletGroups get() = accounts.groups
    internal suspend fun regroup() = accounts.regroup()
    val vault: KeyVault get() = accounts.vault
    val activeId: Long get() = accounts.activeId

    val wallet: StateFlow<WalletInfo?> get() = accounts.wallet
    val walletList: StateFlow<List<WalletEntry>> get() = accounts.walletList

    val shownGen: StateFlow<Long> get() = accounts.shownGen

    @androidx.annotation.VisibleForTesting
    internal fun setWalletForTest(w: WalletInfo) {
        accounts._wallet.value = w
    }

    internal val removed: MutableStateFlow<AccountRemoval.Removed?> get() = removal.removed

    private val _locked = MutableStateFlow(false)
    val locked: StateFlow<Boolean> = _locked

    var lockTimeout: LockTimeout = LockTimeout.ONE_MINUTE
        private set
    private var backgroundAtMs = 0L
    @Volatile private var firstFrameDone = false

    var nav: Nav? = null
        private set

    fun navFor(s: Startup?, vaultExists: () -> Boolean): Nav {
        nav?.let { it.dropSecrets(); return it }
        lockTimeout = s?.lockTimeout ?: LockTimeout.ONE_MINUTE
        val start = StartState.decide(s?.hasWallet, s?.lockTimeout?.let { it == LockTimeout.OFF }, keysPending = s?.keysPending ?: true, vaultExists = vaultExists)
        _locked.value = start.locked
        if (s == null) scope.launch(Dispatchers.IO) { lockTimeout = app.startupBlocking().lockTimeout }
        return Nav(start.route).also { nav = it }
    }

    fun setLockTimeout(t: LockTimeout) {
        lockTimeout = t
        scope.launch { prefs.edit { putString("lock", t.name) } }
    }

    fun unlockWith(activity: Activity, key: VaultKey, byFingerprint: Boolean) {
        scope.launch {
            var offered = false
            var listRead = false
            try {
                listRead = keyFill.fillAtUnlock(key)
                if (!byFingerprint && gate.offerAfterPin && !gate.fingerprintOn && gate.biometricReady()) {
                    gate.offerAfterPin = false
                    gate.offerOnHome(key)
                    offered = true
                }
            } finally {
                if (!offered) key.close()
            }
            if (listRead && accounts._wallet.value != null) accounts.watchWalletList()
            withContext(Dispatchers.Main) { unlocked() }
            if (byFingerprint && withContext(Dispatchers.IO) { gate.checkDue(lockTimeout == LockTimeout.OFF) }) {
                gate.request(PadRequest(PadKind.CHECK, AppText(R.string.pin_check)))?.let { it.close(); gate.checkDone() }
            }
        }
    }

    fun unlocked() {
        _locked.value = false
        accounts._wallet.value?.id?.let { runCatching { notifier.clearWallet(it) } }
        if (DebugEndpoints.noAuthVault) unlockFillForTest = scope.launch {
            unlockFillGateForTest?.invoke()
            fillKeysWithoutPrompt()
        }
    }

    internal var afterNoAuthCheckForTest: (suspend () -> Unit)?
        get() = keyFill.afterNoAuthCheckForTest
        set(v) { keyFill.afterNoAuthCheckForTest = v }

    @Volatile internal var unlockFillForTest: Job? = null

    @Volatile internal var unlockFillGateForTest: (suspend () -> Unit)? = null

    @Volatile internal var activateGateForTest: (suspend () -> Unit)? = null

    internal var snapshotShowGateForTest: (suspend (id: Long) -> Unit)?
        get() = homeState.snapshotShowGateForTest
        set(value) { homeState.snapshotShowGateForTest = value }

    internal var snapshotStepDoneForTest: ((id: Long, kept: Boolean) -> Unit)?
        get() = homeState.snapshotStepDoneForTest
        set(value) { homeState.snapshotStepDoneForTest = value }

    internal var prefetchReadGateForTest: (suspend (id: Long) -> Unit)?
        get() = homeState.prefetchReadGateForTest
        set(value) { homeState.prefetchReadGateForTest = value }

    internal var prefetchStepDoneForTest: ((id: Long, kept: Boolean) -> Unit)?
        get() = homeState.prefetchStepDoneForTest
        set(value) { homeState.prefetchStepDoneForTest = value }

    @Volatile internal var activateNewReadGateForTest: (suspend () -> Unit)? = null

    @Volatile internal var backgroundSaveForTest: Job? = null

    internal var snapshotSaveDoneForTest: ((id: Long, gen: Long, saved: Boolean) -> Unit)?
        get() = accounts.snapshotSaveDoneForTest
        set(value) { accounts.snapshotSaveDoneForTest = value }

    internal var snapshotWriterDispatcherForTest: kotlinx.coroutines.CoroutineDispatcher?
        get() = homeState.snapshotWriterDispatcherForTest
        set(value) { homeState.snapshotWriterDispatcherForTest = value }

    internal var homeBuildGateForTest: (suspend (id: Long, gen: Long) -> Unit)?
        get() = homeState.homeBuildGateForTest
        set(value) { homeState.homeBuildGateForTest = value }

    internal var homeBuildDoneForTest: ((id: Long, gen: Long, kept: Boolean) -> Unit)?
        get() = homeState.homeBuildDoneForTest
        set(value) { homeState.homeBuildDoneForTest = value }

    @androidx.annotation.VisibleForTesting
    internal fun accountsForTest(): AccountSession = accounts

    @androidx.annotation.VisibleForTesting
    internal fun lockForTest() = lock()

    private fun lock() {
        _locked.value = true
        dismissConfirmed()
        nav?.dropSecrets()
        val keep = sends.chainSend?.takeIf { it.signed }
        if (keep == null) sends.chainSend = null
        if (keep !is SendFlow) sendPicker = null
        val reviews = setOf(Route.Review, Route.ChainReview) -
            setOfNotNull(keep?.let { if (it is SendFlow) Route.Review else Route.ChainReview })
        nav?.let { n -> while (((keep !is SendFlow && n.top is Route.Send) || n.top in reviews) && n.back()) Unit }
    }

    fun openTapIntent(intent: android.content.Intent) {
        if (intent.action != TxNotifier.ACTION_OPEN) return
        val copy = android.content.Intent(intent)
        scope.launch {
            val tap = TxNotifier.tapOf(copy, app)
            if (BuildConfig.DEBUG) android.util.Log.d("FlickNotif", "tap intent tap=$tap")
            tap?.let(::openTap)
        }
    }

    fun openTap(tap: TxNotifier.Tap) {
        fun log(m: String) { if (BuildConfig.DEBUG) android.util.Log.d("FlickNotif", "openTap $tap: $m") }
        scope.launch {
            val list = kotlinx.coroutines.withTimeoutOrNull(10_000) {
                accounts._walletList.first { l: List<WalletEntry> -> l.isNotEmpty() }.also { accounts._wallet.first { it != null } }
            } ?: return@launch log("no wallet list in 10 s")
            if (list.none { it.id == tap.walletId && it.saved }) return@launch log("wallet gone")
            val rowThere = tap.rowId >= 0 && store.hasTransaction(tap.walletId, tap.rowId)
            withContext(Dispatchers.Main) {
                runCatching { if (tap.rowId >= 0) notifier.opened(tap.walletId, tap.notificationId) else notifier.clearWallet(tap.walletId) }
                switchTo(tap.walletId)
                val n = nav ?: return@withContext log("no nav")
                if (n.stack.none { it == Route.Home }) return@withContext log("no Home in ${n.stack.toList()}")
                n.popTo { it == Route.Home }
                if (rowThere) n.push(Route.TxDetail(tap.rowId))
                else openActivity(n)
                log("stack ${n.stack.toList()} locked=${_locked.value}")
            }
        }
    }

    fun onForeground() {
        epoch.begin()
        scope.launch { hostHealth.sample() }
        device._foreground.value = true
        if (Diag.on) Diag.trace("app state=foreground locked=${_locked.value} wallet=${accounts._wallet.value?.id}")
        if (firstFrameDone) app.cancelPendingJobs()
        if (firstFrameDone) HistoryJobs.cancel(app)
        val away = engineClock.elapsedMs() - backgroundAtMs
        if (backgroundAtMs != 0L && accounts._wallet.value != null && away >= lockTimeout.ms) lock()
        if (firstFrameDone) market.startPricePoll()
        if (firstFrameDone) liveSync.startLive()
        if (firstFrameDone) checkKeysSoon()
        if (firstFrameDone && !_locked.value) accounts._wallet.value?.id?.let { runCatching { notifier.clearWallet(it) } }
        if (firstFrameDone) updates.onForeground()
    }

    fun onBackground() {
        backgroundAtMs = engineClock.elapsedMs()
        device._foreground.value = false
        dismissConfirmed()
        if (Diag.on) Diag.trace("app state=background")
        epoch.pause()
        market.stopPricePoll()
        backgroundSaveForTest = home.value?.let { h -> scope.launch(Dispatchers.IO) { runCatching { accounts.saveSnapshot(h.walletId, h.walletGen, homeState.snapshotOf(h)) } } }
        if (auth.authPrompts.get() == 0) nav?.let { n -> while (n.top is Route.PhraseView && n.back()) Unit }
        if (auth.authPrompts.get() == 0) nav?.let { n ->
            if (n.stack.any { it is Route.Backup || it is Route.CheckPhrase }) n.popTo { it == Route.Home }
            backupGroup = null
        }
        if (auth.authPrompts.get() == 0) plainLeaves.incrementAndGet()
        if (auth.authPrompts.get() == 0) {
            gate.pad.value?.let { gate.finish(it, null) }
            gate.dropPendingOffer()
        }
        if (lockTimeout == LockTimeout.IMMEDIATELY && accounts._wallet.value != null) lock()
        registry.value.onBackground()
        scope.launch {
            if (accounts._wallet.value != null && liveSync.anyWatched()) PendingJobs.start(app)
            if (accounts._wallet.value != null && !hist.historyAllComplete) HistoryJobs.start(app)
        }
    }

    fun afterFirstFrame() {
        if (firstFrameDone) return
        firstFrameDone = true
        epoch.begin()
        app.cancelPendingJobs()
        scope.launch(Dispatchers.IO) { runCatching { androidx.profileinstaller.ProfileInstaller.writeProfile(app) } }
        scope.launch(Dispatchers.IO) { accounts.noBackupDir }
        market.startPricePoll()
        scope.launch {
            runCatching { FlickCore.warmUp() }
            accounts.retryWipes()
            val load = loadWallet()
            if (load == AccountSession.Load.EMPTY && startReadFoundNoWallet()) runCatching { onboarding.cleanAbandonedImports() }
            if (accounts._wallet.value != null) notifier.watch(scope)
            if (accounts._wallet.value != null) {
                liveSync.sync
                runCatching { SyncJobs.ensureScheduled(app) }
            }
            withContext(Dispatchers.Main) { liveSync.startLive() }
        }
        device.onNetworkBack = {
            epoch.begin()
            liveSync.onNetworkBack()
            hostHealth.sample()
        }
        device.watchConnectivity()
        updates.onForeground()
    }

    val endpoints: Endpoints by lazy { Endpoints(this, EthOwnRpc(this)) }

    private suspend fun startReadFoundNoWallet(): Boolean = withContext(Dispatchers.IO) {
        try {
            accounts.wallets.all().none { it.saved }
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (e: Exception) {
            android.util.Log.w("FlickWipe", "start: wallets not read, no cleanup (${e.javaClass.simpleName})")
            false
        }
    }

    internal suspend fun walletsNowForTest() = accounts.wallets.all()

    internal var dropHook: (suspend (String) -> Unit)?
        get() = accounts.dropHook
        set(v) { accounts.dropHook = v }

    internal suspend fun retryWipesForTest() = accounts.retryWipes()

    internal fun wipeHides(fileName: String): Boolean = accounts.wipe.hides(fileName)

    private val ownRpcs: Map<ChainKind, Endpoints> by lazy { mapOf(ChainKind.ETH to endpoints) }

    fun ownRpc(chain: ChainKind): Endpoints? = ownRpcs[chain]

    internal val ethEngineOrNull: SyncEngine? get() = liveSync.engineOrNull


    private suspend fun loadWallet(): AccountSession.Load {
        ownRpcs.values.forEach { runCatching { it.load() } }
        runCatching { btcw.loadOwn() }
        runCatching { btcw.fillReceive() }
        runCatching { checked.loadFrom(store) }.onFailure { if (!checked.loaded) checked.seed(CheckedStore.Startup.empty()) }
        val load = accounts.loadList()
        if (load != AccountSession.Load.UNAVAILABLE) afterListOpened()
        return load
    }

    internal suspend fun recoverWallets(): List<Long> = accounts.recoverWallets()

    internal var recoverHook: (suspend () -> Unit)?
        get() = accounts.recoverHook
        set(v) { accounts.recoverHook = v }

    val listUnavailable: StateFlow<Boolean> get() = accounts.listUnavailable

    val walletListRetrying: StateFlow<Boolean> get() = accounts.listRetrying

    private val _walletListRetryFailures = MutableStateFlow(0)

    val walletListRetryFailures: StateFlow<Int> = _walletListRetryFailures

    internal var listHook: (suspend (attempt: Int) -> Unit)?
        get() = accounts.listHook
        set(v) { accounts.listHook = v }

    internal val listWatching: Boolean get() = accounts.listWatching

    @Volatile internal var retryJob: Deferred<Boolean>? = null
        private set

    fun requestWalletListRetry() {
        startRetry()
    }

    suspend fun retryWalletList(): Boolean = startRetry()?.await() ?: false

    private fun startRetry(): Deferred<Boolean>? {
        if (_locked.value) return null
        if (!accounts.claimRetry()) return null
        return scope.async(start = CoroutineStart.ATOMIC) {
            try {
                retryOnce()
            } finally {
                accounts.releaseRetry()
            }
        }.also { retryJob = it }
    }

    private suspend fun retryOnce(): Boolean {
        when (accounts.retryList()) {
            AccountSession.Retry.OPENED -> Unit
            AccountSession.Retry.FAILED -> {
                _walletListRetryFailures.value += 1
                return false
            }
            AccountSession.Retry.NOT_NEEDED -> return false
        }
        afterListOpened()
        if (accounts._wallet.value != null) {
            notifier.watch(scope)
            liveSync.sync
            runCatching { SyncJobs.ensureScheduled(app) }
        }
        withContext(Dispatchers.Main) { liveSync.startLive() }
        return true
    }

    private suspend fun afterListOpened() {
        keys.loadKeyFlag()
        checkKeysSoon()
        accounts.watchWalletList()
    }

    suspend fun showRecovered(restored: Collection<Long>) = withContext(Dispatchers.IO) {
        if (restored.isEmpty()) return@withContext
        accounts.publishRecovered { rows ->
            val list = rows.list
            if (accounts._wallet.value != null || list.isEmpty()) return@publishRecovered
            val saved = ActiveWallet.read(prefs)
            val e = list.firstOrNull { it.id == saved } ?: list.first()
            runCatching { SyncJobs.ensureScheduled(app) }
            notifier.watch(scope)
            if (!withContext(Dispatchers.Main) { setActive(e, null, readNow = true) }) return@publishRecovered
            afterListOpened()
        }
    }

    internal suspend fun newWalletId(): Long = accounts.newWalletId()

    internal val epoch = Epoch()

    val refreshEnds: StateFlow<RefreshStates.End?> get() = liveSync.refreshEnds
    val wsEndpoint: StateFlow<String?> get() = liveSync.wsEndpoint
    internal fun sendService(account: WalletInfo) =
        liveSync.sync.sendService(repoFor(account.id, account.address), checkNotNull(account.address) { "no Ethereum address" })
    internal fun replaceEthEndpoints(list: List<EndpointConfig>) =
        liveSync.sync.replaceEndpoints(list)
    private val gestures = object : ScreenInput() {
        override fun accept(wallet: Long, address: String): Boolean {
            scope.launch { importScan.runOwed() }
            scope.launch { importsOnOpen() }
            return liveSync.pull(wallet, address)
        }
    }

    @androidx.compose.runtime.Composable
    internal fun Render(nav: Nav, activity: androidx.activity.ComponentActivity,
        startup: Startup?, onLockChange: () -> Unit, onIdle: (Boolean) -> Unit) {
        val selected = wallet.collectAsStateWithLifecycle().value
        val hidden = locked.collectAsStateWithLifecycle().value
        val action = androidx.compose.runtime.remember(this, selected?.id, selected?.address, hidden) {
            if (hidden || selected == null) null else gestures.bind(selected.id, selected.address.orEmpty())
        }
        androidx.compose.runtime.DisposableEffect(action) { onDispose { action?.dispose() } }
        androidx.compose.runtime.CompositionLocalProvider(LocalPull provides (action ?: {})) {
            AppScreens(nav, this, activity, startup, onLockChange, onIdle)
        }
    }

    internal val refreshMarks: StateFlow<RefreshMarks> get() = liveSync._refresh

    val walletStatus: StateFlow<WalletVerdict?> get() = homeState.status

    fun walletStatusOf(id: Long): kotlinx.coroutines.flow.Flow<WalletVerdict> = homeState.statusOf(id)

    fun readOnScreenOpen() {
        val id = accounts._wallet.value?.id ?: return
        if (!liveSync.liveStarted) return
        launchRefresh(id, manual = false)
        scope.launch { importScan.runOwed() }
        scope.launch { importsOnOpen() }
    }

    fun readListedWallets() {
        if (!liveSync.liveStarted) return
        val ids = accounts._walletList.value.filter { it.saved && it.id !in accounts.removedIds && !it.hidden }.map { it.id }
        scope.launch {
            for (id in ids) {
                runCatching { chains.refresh(id, manual = false) }
            }
        }
    }

    internal fun tronOrder(id: Long) = tronw.tronSync.authority(id)
    internal fun beginTronFee(id: Long) = tronw.tronSync.beginFee(id)

    suspend fun pendingCheck(): Boolean = drain.operation("pending") { liveSync.pendingCheck() }
    suspend fun syncRound() = drain.operation("sync") { liveSync.syncRound() }
    suspend fun finalityEvidence(id: Long, address: String?) = drain.operation("finality") { address?.let { liveSync.finalityEvidence(id, it) } }
    val head: StateFlow<Long?> get() = liveSync.head

    val history: StateFlow<HistoryBackfill.State?> get() = hist.history
    val historyRunning: StateFlow<Boolean> get() = hist.historyRunning
    val historyOf: StateFlow<Map<Long, WalletHistory>> get() = hist.historyOf
    val historyNotice: StateFlow<HistoryNotice?> get() = hist.historyNotice
    val historyHost: String get() = hist.historyHost
    val historyOn: Boolean get() = DebugEndpoints.historyEnabled()
    suspend fun historyStep(maxMs: Long, fromJob: Boolean = false): Boolean = drain.operation("history") { hist.historyStep(maxMs, fromJob) }
    val historySource: HistorySource get() = hist.historySource
    suspend fun awaitNewest(id: Long, address: String) = hist.awaitNewest(id, address)
    val spinnerMemory: HistorySpinnerMemory get() = hist.spinnerMemory
    fun dismissHistoryNotice(episode: Long) = hist.dismissHistoryNotice(episode)

    val online: StateFlow<Boolean> get() = device.online

    val activeSnapshot: StateFlow<UiSnapshot?> get() = homeState.activeSnapshot
    val home: StateFlow<HomeUi?> get() = homeState.home
    fun homeOf(id: Long, address: String?, gen: Long): kotlinx.coroutines.flow.Flow<HomeUi> = homeState.homeOf(id, address, gen)
    fun cachedHome(id: Long, gen: Long): HomeUi? = homeState.cachedHome(id, gen)
    internal fun snapshotOf(h: HomeUi): UiSnapshot = homeState.snapshotOf(h)
    val display: StateFlow<Map<AssetId, AssetDisplay>> get() = homeState.display
    fun setDisplay(asset: AssetId, d: AssetDisplay) = homeState.setDisplay(asset, d)
    val fees: StateFlow<FeeEstimate?> get() = market.fees
    val assetSort: StateFlow<AssetSort.Pref?> get() = homeState.assetSort
    fun updateAssetSort(change: (AssetSort.Pref) -> AssetSort.Pref) = homeState.updateAssetSort(change)
    fun startSnapshotWriter() = homeState.startSnapshotWriter()
    fun cachedSnapshot(id: Long): UiSnapshot? = homeState.cachedSnapshot(id)
    fun prefetchSnapshots() = homeState.prefetchSnapshots()
    val sheetRows: StateFlow<List<SheetRow>> get() = homeState.sheetRows
    val sheetItems: StateFlow<List<WalletSheet.Item>> get() = homeState.sheetItems
    val editItems: StateFlow<List<WalletSheet.EditItem>> get() = homeState.editItems

    val groupsNow: StateFlow<List<WalletGroup>> get() = homeState.groupsNow

    val accountNames: StateFlow<AccountNames.Names> by lazy {
        kotlinx.coroutines.flow.combine(accounts.walletList, accounts.walletGroups) { l, g -> AccountNames.Names(l, g) }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, namesNow())
    }

    fun namesNow(): AccountNames.Names = AccountNames.Names(accounts._walletList.value, accounts.walletGroups.value)

    fun recentOf(id: Long, address: String?): kotlinx.coroutines.flow.Flow<List<RowUi>> = rows.recentOf(id, address)
    val amountUsd: StateFlow<AmountUsd.Inputs> get() = rows.amountUsd
    val rowPrices: kotlinx.coroutines.flow.Flow<AmountUsd.Inputs> get() = rows.rowUsd
    val savedPrices: StateFlow<AmountUsd.Inputs?> get() = rows.savedUsd
    val activityRows: StateFlow<StoreActivityRows> get() = rows.activityRows
    fun transaction(id: Long) = rows.transaction(id)
    val activity: StateFlow<List<TxRow>> get() = rows.activity
    val checkedMs: StateFlow<Long?> get() = rows.checkedMs
    fun lastRowsOf(asset: AssetId?): ActivityList = rows.lastRowsOf(asset)
    fun assetRows(asset: AssetId?): kotlinx.coroutines.flow.Flow<ActivityList> = rows.assetRows(asset)
    val activityAll: StateFlow<Pair<Long, ActivityList>?> get() = rows.activityAll
    val recent: StateFlow<Pair<Long, List<RowUi>>?> get() = rows.recent

    val activityList = androidx.compose.foundation.lazy.LazyListState()

    fun openActivity(nav: Nav) {
        scope.launch(Dispatchers.Main.immediate) { runCatching { activityList.scrollToItem(0) } }
        nav.push(Route.Activity)
    }

    val btcNet: BtcNetwork get() = btcw.btcNet
    val btc: BtcSync get() = btcw.btc

    val btcReceive: StateFlow<Map<Long, String>?> get() = btcw.receive

    val btcOwn: StateFlow<Map<String, Long>?> get() = btcw.own
    val btcServers: BtcServers get() = btcw.btcServers
    val btcGate: BtcRequestGate get() = btcw.btcGate
    fun btcServerRoles(): List<BtcServerRole> = btcw.btcServerRoles()
    suspend fun probeBtcServers() = drain.operation("btc-probe") { btcw.probeBtcServers() }

    val ownBtc: StateFlow<OwnBtcServer?> get() = btcw.ownServer
    val ownBtcCertChanged: StateFlow<String?> get() = btcw.certChanged

    val ownBtcUnreadable: StateFlow<Boolean> get() = btcw.ownUnreadable
    suspend fun saveOwnBtc(s: OwnBtcServer) = btcw.saveOwn(s)
    suspend fun ownBtcUsePublic() = btcw.usePublic()
    suspend fun ownBtcTrustNew(sha256: String) = btcw.trustNew(sha256)
    suspend fun forgetOwnBtc(): String? = btcw.forgetOwn()
    suspend fun undoForgetOwnBtc() = btcw.undoForget()
    suspend fun tryOwnBtcNow() = btcw.tryOwnNow()
    val btcSync: BtcChainSync get() = btcw.btcSync
    val btcTip: StateFlow<Long?> get() = btcw.btcTip
    fun refreshBtc(id: Long, manual: Boolean = true) = btcw.refreshBtc(id, manual)

    suspend fun fillKeysWithoutPrompt() = keyFill.fillWithoutPrompt()

    suspend fun keyMissing(chain: ChainKind): Boolean = keyFill.keyMissing(chain)

    fun markReady(chain: ChainKind) = ChainReady.set(prefs, chain, true)

    suspend fun walletsMissingKeys(): List<WalletEntry> = keyFill.walletsMissingKeys()

    suspend fun markKeysReady() = keyFill.markKeysReady()

    suspend fun storeMissingKeys(key: VaultKey): List<Long> = keyFill.storeMissingKeys(key)

    val prices: PriceService get() = market.prices
    suspend fun probePriceSources() = drain.operation("prices-probe") { market.probePriceSources() }
    suspend fun pricesSavedAtMs(): Long? = market.pricesSavedAtMs()
    fun refreshPrices(): kotlinx.coroutines.Deferred<Unit> = market.refreshPrices()

    fun chainInputsOf(id: Long): kotlinx.coroutines.flow.Flow<List<ChainInputs>> = modelChainInputsOf(id, btcw, tronw, solw)

    val tronAddresses: StateFlow<Map<Long, String>> get() = tronw.addresses

    internal val tronSyncOrNull: TronSync? get() = if (tronw.hasKeys) tronw.tronSync.tron else null

    internal val tronNet: TronNetwork get() = tronw.net

    fun endpointHealth(): EndpointHealth = endpointHealthOf(serverListInput())
    private fun endpointHealthOf(input: ServerList.Input) = EndpointHealth.of(input, ServerLines.priceGroups(prices.status.value, prices.order))
    suspend fun probeTronServers(tron: Boolean = true, solana: Boolean = true) = drain.operation("tron-probe") {
        kotlinx.coroutines.supervisorScope {
            if (solana) launch { if (solw.hasKeys) runCatching { solw.client.probeEndpoints() } }
            if (tron) tronw.probe()
        }
    }

    suspend fun probeEthServers() { drain.operation("eth-probe") { liveSync.engineOrNull?.probeEndpoints() } }

    private suspend fun probe(kind: ChainKind) {
        when (kind) {
            ChainKind.BTC -> probeBtcServers()
            ChainKind.ETH -> probeEthServers()
            ChainKind.BNB -> drain.operation("bnb-probe") { bnb.probe() }
            ChainKind.TRON -> probeTronServers(solana = false)
            ChainKind.SOLANA -> probeTronServers(tron = false)
        }
    }

    suspend fun watchHosts(): Nothing = hostHealth.watch()

    fun serverListInput(nowMs: Long = Clock.System.nowMs()): ServerList.Input {
        val groups = hostHealth.groups
        hostHealth.sample()
        return inputOf(groups.value, nowMs)
    }

    private fun inputOf(groups: Map<ChainKind, ServerList.ChainGroup>, nowMs: Long) = ServerList.Input(
        nowMs = nowMs,
        online = online.value,
        chains = groups.values.toList(),
        prices = ServerLines.prices(this.prices.status.value, this.prices.order).map { priceHealth(it) },
        pricesSavedMs = market.pricesSavedAt.value,
    )

    val serverList: StateFlow<ServerList.Input> by lazy {
        kotlinx.coroutines.flow.combine(hostHealth.groups, online, prices.status, market.pricesSavedAt) { g, _, _, _ -> inputOf(g, wallTime()) }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), serverListInput())
    }

    val endpointStatus: StateFlow<EndpointHealth> by lazy {
        serverList.map { endpointHealthOf(it) }.distinctUntilChanged()
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), endpointHealth())
    }

    val hostGroups: StateFlow<Map<ChainKind, ServerList.ChainGroup>> get() = hostHealth.groups

    private fun serverGroup(kind: ChainKind): ServerList.ChainGroup = when (kind) {
        ChainKind.BTC -> {
            val btcStatus = btcServers.status()
            val own = btcw.ownServer.value
            val btcOwn = if (btcw.ownUnreadable.value) ServerList.Own(HostState("", HostState.State.STOPPED, HostState.Reason.UNREADABLE), on = true)
            else own?.let { o ->
                val st = btcStatus[o.host] ?: HostState(o.host)
                val h = if (o.on && btcw.certChanged.value != null) HostState(o.host, HostState.State.STOPPED, HostState.Reason.CERT_CHANGED, st.sinceMs) else st
                ServerList.Own(h, o.on, plain = !o.tls)
            }
            ServerList.ChainGroup(kind, btcw.publicBtcHosts().map { h -> btcStatus[h] ?: HostState(h) }, own = btcOwn, ownEntry = true, ownExclusive = true)
        }
        ChainKind.BNB -> ServerList.ChainGroup(kind, if (bnbSession.isInitialized()) bnb.hosts()
            else BnbSession.defaults.map { HostState(it.host) })
        ChainKind.ETH -> rpcGroup(kind, ownRpc(kind)!!, history = hist.hostStates())
        ChainKind.SOLANA -> ServerList.ChainGroup(
            kind,
            if (solw.clientBuilt) solw.client.pool.states.map { it.hostState() } else solw.net.endpoints.map { HostState(it.host) },
            account = solw.hasKeys,
        )
        ChainKind.TRON -> ServerList.ChainGroup(
            kind,
            tronw.servers().sortedBy { ServerList.TRON_ORDER.indexOf(it.host).let { i -> if (i < 0) Int.MAX_VALUE else i } },
            account = tronw.hasKeys || tronAddresses.value.isNotEmpty(),
        )
    }

    private fun rpcGroup(kind: ChainKind, rpc: Endpoints, history: List<HostState> = emptyList()): ServerList.ChainGroup {
        val states = rpc.states()
        val publics = states.filter { it.config.kind != EndpointKind.OWN }.map { it.hostState() }
        val own = rpc.ownHost?.let { host -> ServerList.Own(rpc.ownState()?.hostState() ?: HostState(host), rpc.ownOn, plain = rpc.ownPlain) }
        return ServerList.ChainGroup(kind, publics, history = history, own = own, ownEntry = true)
    }

    private fun priceHealth(l: ServerLine): HostState = when (l.pill) {
        null -> HostState(l.host)
        Pill.UP -> HostState(l.host, HostState.State.UP)
        Pill.SLOW -> HostState(l.host, HostState.State.SLOW)
        Pill.RATE_LIMITED -> HostState(l.host, HostState.State.RATE_LIMITED)
        Pill.LAGGING -> HostState(l.host, HostState.State.DOWN, HostState.Reason.BEHIND)
        Pill.WRONG -> HostState(l.host, HostState.State.DOWN, HostState.Reason.WRONG_NETWORK)
        Pill.DOWN -> HostState(l.host, HostState.State.DOWN)
    }

    val keyInvalidated: StateFlow<Boolean> get() = keys.keyInvalidated
    fun markKeyInvalidated() = keys.markKeyInvalidated()
    fun knownGoneAccount(groupId: Long?): Long? = keys.knownGoneAccount(groupId)

    private var keyCheck: kotlinx.coroutines.Job? = null

    @androidx.annotation.VisibleForTesting
    internal fun keyCheckForTest(): kotlinx.coroutines.Job? = keyCheck
    private fun checkKeysSoon() {
        if (keyCheck?.isActive == true) return
        keyCheck = scope.launch {
            kotlinx.coroutines.delay(KEY_CHECK_DELAY_MS)
            keys.checkKeys()
        }
    }
    fun deviceSecure(): Boolean = accounts.deviceSecureNow()
    suspend fun rekey(activity: Activity, phrase: String): String? = keys.rekey(activity, phrase)

    private fun backToRekey(nav: Nav, notice: String?) {
        _importNotice.value = notice
        if ((nav.top as? Route.Work)?.kind == Route.WorkKind.REKEY) nav.openRekey(replace = true)
    }

    internal suspend fun submitRekey(nav: Nav, activity: Activity, phrase: String): String? {
        _importNotice.value = null
        val answer = kotlinx.coroutines.CompletableDeferred<String?>()
        scope.launch(Dispatchers.Main) {
            var committed = false
            val r = keys.rekey(activity, phrase) {
                withContext(Dispatchers.Main.immediate) { committed = nav.commit(Route.Work(Route.WorkKind.REKEY)) != null }
                answer.complete(null)
            }
            if (!committed) answer.complete(r)
            else if (r == null) { if ((nav.top as? Route.Work)?.kind == Route.WorkKind.REKEY) nav.back() }
            else backToRekey(nav, r)
        }
        return answer.await()
    }

    internal fun useOldPinFromRekey(nav: Nav) {
        nav.commit(Route.Work(Route.WorkKind.REKEY)) ?: return
        scope.launch(Dispatchers.Main) {
            val r = useOldPin()
            if (r == null) { if ((nav.top as? Route.Work)?.kind == Route.WorkKind.REKEY) nav.back() }
            else backToRekey(nav, r.takeIf { it != "cancelled" })
        }
    }

    fun holdPin(pin: ByteArray) = onboarding.holdPin(pin)

    fun dropPendingPin() = onboarding.dropPin()

    internal var saveHook: (suspend (String) -> Unit)?
        get() = onboarding.saveHook
        set(v) { onboarding.saveHook = v }

    internal var importReplaceHook: (suspend (String) -> Unit)?
        get() = onboarding.replaceHook
        set(v) { onboarding.replaceHook = v }

    internal var importLimitDispatcher: kotlinx.coroutines.CoroutineDispatcher?
        get() = onboarding.limitDispatcher
        set(v) { onboarding.limitDispatcher = v }

    internal fun watchWalletListForTest() = accounts.watchWalletList()

    private val setPinKey = java.util.concurrent.atomic.AtomicReference<Lease<VaultKey>?>(null)

    fun holdSetPinKey(key: VaultKey) {
        setPinKey.getAndSet(Lease(key))?.discard()
    }

    fun dropSetPinKey() {
        setPinKey.getAndSet(null)?.discard()
    }

    suspend fun changePin(pin: ByteArray): String? {
        val lease = setPinKey.get() ?: return "cancelled"
        val key = lease.acquire() ?: return "cancelled"
        return try {
            gate.setPin(pin, key)
            null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: app.flickwallet.core.security.PinVault.WriteUnconfirmed) {
            AppText(R.string.pin_change_unconfirmed)
        } catch (_: java.io.IOException) {
            AppText(R.string.pin_storage)
        } catch (e: Exception) {
            android.util.Log.w("FlickPin", "change PIN: not confirmed (${e.javaClass.simpleName})")
            AppText(R.string.pin_change_unconfirmed)
        } finally {
            setPinKey.compareAndSet(lease, null)
            lease.discard()
            lease.release()
        }
    }

    private val _migrating = MutableStateFlow(false)

    val migrating: StateFlow<Boolean> = _migrating

    fun checkMigration() {
        gate.loadState()
        _migrating.value = gate.migration.needed()
        if (_migrating.value) _locked.value = false
        if (!_migrating.value) scope.launch(Dispatchers.IO) { gate.dropWindow() }
        if (_migrating.value && DebugEndpoints.noAuthVault) scope.launch {
            for (id in migrationPending()) openV1(null, id, 0, 0)
            finishMigration(null, KeyGate.TEST_PIN.toByteArray())
        }
    }

    private val migrationOpened = java.util.concurrent.ConcurrentHashMap<Long, Lease<WalletSecret>>()

    suspend fun migrationPending(): List<Long> = withContext(Dispatchers.IO) {
        gate.v1.ids().filter { !migrationOpened.containsKey(it) && it !in migrationDead }.filter { id ->
            try {
                gate.v1Vault(id).decryptCipher()
                true
            } catch (_: VaultException.KeyInvalidated) {
                false
            } catch (_: VaultException.Corrupt) {
                false
            } catch (_: VaultException.NoBlob) {
                false
            } catch (e: Exception) {
                android.util.Log.w("FlickPin", "PIN update: v1 vault kept after a key error (${e.javaClass.simpleName})")
                true
            }
        }
    }

    suspend fun openV1(activity: Activity?, id: Long, step: Int, of: Int): Boolean {
        val v = gate.v1Vault(id)
        val cipher = withContext(Dispatchers.IO) { runCatching { v.decryptCipher() }.getOrNull() } ?: return false
        val ok = if (DebugEndpoints.noAuthVault || activity == null) cipher.takeIf { DebugEndpoints.noAuthVault } ?: return false else (auth.counted { Auth.prompt(activity, AppText(R.string.pin_unlock_title), if (of > 1) AppText(R.string.auth_step_of, step, of) else null, cipher) } as? Auth.Result.Ok)?.let { it.cipher ?: cipher } ?: return false
        val secret = withContext(Dispatchers.IO) {
            try {
                v.open(ok)
            } catch (_: VaultException.Corrupt) {
                migrationDead += id
                null
            } catch (e: Exception) {
                android.util.Log.w("FlickPin", "PIN update: v1 vault not opened (${e.javaClass.simpleName})")
                null
            }
        } ?: return id in migrationDead
        migrationOpened.put(id, Lease(secret))?.discard()
        return true
    }

    private val migrationDead: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun showPendingOffer(activity: Activity) {
        scope.launch(Dispatchers.Main) { gate.runPendingOffer(activity) }
    }

    fun authPromptsOpen(): Int = auth.authPrompts.get()

    fun dropMigration() {
        for (id in migrationOpened.keys) migrationOpened.remove(id)?.discard()
    }

    suspend fun finishMigration(activity: Activity?, pin: ByteArray): String? {
        currentCoroutineContext().ensureActive()
        val held = migrationOpened.mapNotNull { (id, lease) -> lease.acquire()?.let { Triple(id, lease, it) } }
        try {
            val heldIds = held.map { (id, _, _) -> id }.toSet()
            if (migrationPending().any { it !in heldIds }) return null
            val opened = held.associate { (id, _, secret) -> id to secret }
            val pinOnDisk = java.util.concurrent.atomic.AtomicBoolean(false)
            val now = Clock.System.nowMs()
            val key = try {
                withOwned(VaultKey::close) {
                    try {
                        val key = gate.migration.migrate(pin, gate.params(), opened, null, now)
                        try {
                            afterMigrationCommit(opened, key, now)
                        } catch (e: Throwable) {
                            key.close()
                            throw e
                        }
                        key
                    } finally {
                        pinOnDisk.set(gate.vault.hasPin())
                        _migrating.value = gate.migration.needed()
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (pinOnDisk.get()) endMigrationLocked()
                throw e
            } catch (_: app.flickwallet.core.security.VaultMigration.AlreadyUpdated) {
                endMigrationLocked()
                return null
            } catch (e: Exception) {
                if (pinOnDisk.get()) {
                    android.util.Log.w("FlickPin", "PIN update: ended locked after a failure (${e.javaClass.simpleName})")
                    endMigrationLocked()
                    return null
                }
                if (e is java.io.IOException) return AppText(R.string.pin_storage)
                android.util.Log.w("FlickPin", "PIN update: migration failed (${e.javaClass.simpleName})")
                return AppText(R.string.pin_update_failed)
            }
            if (activity != null && !DebugEndpoints.noAuthVault && gate.biometricReady()) {
                gate.offerOnHome(key)
            } else {
                key.close()
            }
            unlocked()
            return null
        } finally {
            held.forEach { (_, lease, _) -> lease.release() }
        }
    }

    private suspend fun afterMigrationCommit(opened: Map<Long, WalletSecret>, key: VaultKey, now: Long) {
        for ((vid, secret) in opened) {
            val id0 = runCatching { FlickCore.deriveAccounts(secret, coreNetwork, listOf(0)).single().address }.getOrNull() ?: continue
            accounts._walletList.value.filter { (accounts.vaultIds[it.id] ?: it.id) == vid && it.groupAddress == null }
                .forEach { runCatching { accounts.wallets.setGroupAddress(it.id, id0) } }
        }
        dropMigration()
        gate.pinCheck = gate.pinCheck.afterCorrectPin(now)
        keyFill.storeMissingKeys(key)
        keys.markKeyInvalidated()
    }

    private fun endMigrationLocked() {
        dropMigration()
        _locked.value = true
        dismissConfirmed()
    }

    val stranded: StateFlow<Boolean> get() = keys.stranded

    suspend fun useOldPin(): String? = keys.useOldPin()

    sealed interface PhraseMatch {
        class Ok(val secret: WalletSecret, val vaults: List<Long>) : PhraseMatch
        class Error(val text: String) : PhraseMatch
    }

    suspend fun matchPhrase(text: String): PhraseMatch = withContext(Dispatchers.Default) {
        val secret = try {
            FlickCore.importPhrase(text)
        } catch (_: CoreFailure) {
            return@withContext PhraseMatch.Error(AppText(R.string.rekey_invalid_phrase))
        }
        val id0 = FlickCore.deriveAccounts(secret, coreNetwork, listOf(0)).single().address
        val hits = accounts._walletList.value.filter { e ->
            e.address != null && !e.watch && (
                e.groupAddress?.equals(id0, ignoreCase = true)
                    ?: (e.accountIndex?.let { i -> FlickCore.deriveAccounts(secret, coreNetwork, listOf(i)).single().address.equals(e.address, ignoreCase = true) } == true)
                )
        }
        if (hits.isEmpty()) {
            secret.close()
            return@withContext PhraseMatch.Error(AppText(R.string.phrase_not_on_phone))
        }
        PhraseMatch.Ok(secret, hits.map { gate.vaultIdOf(it.id) }.distinct())
    }

    fun afterNewPin(@Suppress("UNUSED_PARAMETER") key: VaultKey) {
        keys.markKeyInvalidated()
    }

    var lastAsset: AssetId?
        get() = sends.lastAsset
        set(value) { sends.lastAsset = value }
    var send: SendFlow?
        get() = sends.send
        set(value) { sends.send = value }
    fun backfillFee(hash: String) = sends.backfillFee(hash)

    fun backfillTronFee(hash: String) {
        val id = accounts._wallet.value?.id ?: return
        val tron = tronSyncOrNull ?: return
        val order = tronw.tronSync.authority(id)
        scope.launch(kotlinx.coroutines.Dispatchers.IO + order) { runCatching { tron.backfillFee(id, hash) } }
    }
    suspend fun tronSentByWallet(rowId: Long): Boolean = drain.operation("tron-detail") {
        val id = accounts._wallet.value?.id ?: return@operation false
        val tron = tronSyncOrNull ?: return@operation false
        val a = tron.tronAddress(id) ?: return@operation false
        tron.repository(id, a).sentByThisWallet(rowId)
    }
    fun resolveSendersSoon() = sends.resolveSendersSoon()
    suspend fun sendNow(row: TxRow): String? = sends.sendNow(row)
    val checking: androidx.compose.runtime.snapshots.SnapshotStateMap<String, Long> get() = sends.checking
    fun startSpeedUp(row: TxRow): SendFlow = sends.startSpeedUp(row)
    var chainSend: OpenSend?
        get() = sends.chainSend
        set(value) { sends.chainSend = value }

    val chainFlow: ChainSendFlow<*>? get() = sends.chainFlow

    fun refreshTron(id: Long) {
        chains.launchRefreshOf(scope, ChainKind.TRON, id)
    }
    var sendPicker: SendPicker?
        get() = sends.picker
        set(value) { sends.picker = value }
    fun pickerFor(route: Route.Send): SendPicker = sends.pickerFor(route)
    fun ethSendFor(asset: AssetId): SendFlow = sends.ethSendFor(asset)
    fun chainSendFor(asset: AssetId): ChainSendFlow<*>? = sends.chainSendFor(asset)
    fun endSend() = sends.endSend()
    fun startSend(asset: AssetId?): SendFlow = sends.startSend(asset)

    val pendingWords: List<String> get() = onboarding.pendingWords
    val pendingName: String get() = onboarding.pendingName
    val adding: Boolean get() = onboarding.adding
    suspend fun createWallet(): List<String> = onboarding.createWallet()
    fun discardPending() = onboarding.discardPending()

    sealed interface ImportResult {
        data object Ok : ImportResult
        data class UnknownWord(val position: Int) : ImportResult
        data object BadChecksum : ImportResult
        data class WrongCount(val count: Int) : ImportResult
    }

    suspend fun importPhrase(phrase: String, replace: Long? = null): ImportResult = onboarding.importPhrase(phrase, replace)

    val watchDraft = MutableStateFlow<app.flickwallet.data.store.WatchTarget?>(null)

    suspend fun checkWatch(text: String): WatchCheck = withContext(Dispatchers.Default) {
        when (val c = WatchChecks.parse(coreNetwork, text)) {
            is WatchCheck.Ok -> {
                val conflict = runCatching { groups.watchConflict(c.target) }.getOrNull()
                conflict?.let { k -> WatchChecks.conflictLine(k, runCatching { groups.groups() }.getOrDefault(emptyList())) }
                    ?.let { WatchCheck.Refused(it) } ?: c
            }
            else -> c
        }
    }

    suspend fun watchIsFirst(): Boolean = withContext(Dispatchers.IO) { !gate.hasPin() && wallets.all().none { it.saved } }

    private suspend fun openWatchHistory(id: Long, address: String) {
        runCatching { liveSync.sync.openHistory(repoFor(id, address), imported = true) }
    }

    suspend fun addWatchNow(target: app.flickwallet.data.store.WatchTarget, name: String): SaveResult {
        val typed = when (val c = WalletNaming.check(name, takenWalletNames())) {
            is WalletNaming.Check.Ok -> c.name
            WalletNaming.Check.Blank -> null
            is WalletNaming.Check.Taken -> return SaveResult.Failed(AppText(R.string.naming_taken))
            is WalletNaming.Check.TooLong -> return SaveResult.Failed(AppText(R.string.naming_too_long, WalletRules.MAX_NAME))
        }
        val first = try { watchIsFirst() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {
            return SaveResult.Failed(AppText(R.string.rekey_not_saved_retry))
        }
        val pin = if (first) onboarding.pinForFirstSave() ?: return SaveResult.Failed(AppText(R.string.save_pin_first)) else null
        var key: VaultKey? = null
        var offered = false
        try {
            val btcAddress = if (target.chain == ChainKind.BTC && target.accountKey) FlickCore.btcAddress(coreNetwork, target.value, 0, 0) else null
            val id = accounts.newWalletId()
            val gen = wallets.generation
            if (pin != null) {
                key = VaultKey.generate()
                gate.setPin(pin, key)
            }
            val added = try {
                withContext(Dispatchers.IO) { groups.addWatch(target, id, wallTime(), typed, btcAddress) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("FlickWatch", "watch: not saved (${e.javaClass.simpleName})")
                null
            }
            val line = when (added) {
                is WatchAdd.Added -> null
                null -> AppText(R.string.rekey_not_saved_retry)
                else -> WatchChecks.conflictLine(added, runCatching { groups.groups() }.getOrDefault(emptyList()))
            }
            if (line != null) {
                if (first) runCatching { withContext(Dispatchers.IO) { gate.destroyAll() } }
                return SaveResult.Failed(line)
            }
            if (first) {
                onboarding.dropPin()
                if (!DebugEndpoints.noAuthVault && gate.biometricReady()) key?.let { gate.offerOnHome(it); offered = true }
            }
            when (target.chain) {
                ChainKind.TRON -> tronw.keysStored()
                ChainKind.SOLANA -> solw.keysStored()
                else -> {}
            }
            if (target.chain == ChainKind.ETH) {
                hist.markImported(id)
                scope.launch(Dispatchers.IO) { openWatchHistory(id, target.value) }
            }
            activateNew(id, gen)
            return SaveResult.Ok
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("FlickWatch", "watch: not saved (${e.javaClass.simpleName})")
            if (first) runCatching { withContext(Dispatchers.IO) { gate.destroyAll() } }
            return SaveResult.Failed(AppText(R.string.rekey_not_saved_retry))
        } finally {
            pin?.fill(0)
            if (!offered) key?.close()
        }
    }

    sealed interface SaveResult {
        data object Ok : SaveResult
        data object Cancelled : SaveResult
        data class Failed(val message: String) : SaveResult
    }

    suspend fun duplicateOfPending(): WalletEntry? = onboarding.duplicateOfPending()

    sealed interface PhraseState {
        data object Valid : PhraseState
        data object Invalid : PhraseState
        data class Duplicate(val wallet: WalletEntry) : PhraseState
        data class Watched(val wallet: WalletEntry, val address: String) : PhraseState
    }

    suspend fun checkPhrase(words: List<String>): PhraseState = onboarding.checkPhrase(words)

    fun noteGroupAddress(w: WalletInfo, secret: WalletSecret) = keys.noteGroupAddress(w, secret)

    internal val holdsPendingPhrase: Boolean get() = onboarding.holdsPendingPhrase
    suspend fun savePending(activity: Activity, name: String? = null): SaveResult = onboarding.savePending(activity, name)
    suspend fun finishCreate() = onboarding.finishCreate()

    suspend fun createNow(activity: Activity, name: String? = null): SaveResult = onboarding.createNow(activity, name)

    val walletNameDraft = MutableStateFlow("")

    suspend fun takenWalletNames(): List<String> = onboarding.takenWalletNames()

    suspend fun nextWalletName(): String = onboarding.nextWalletName()

    internal val createsEnded: Int get() = onboarding.createsEnded.get()

    sealed interface ImportFinish {
        data class Opened(val id: Long) : ImportFinish
        data object Refused : ImportFinish
        data class Failed(val message: String) : ImportFinish
    }

    suspend fun finishImportResult(): ImportFinish = onboarding.finishImport()

    internal val importStep: StateFlow<WalletOnboarding.ImportStep?> get() = onboarding.importStep

    @Volatile private var pastedDigest: ByteArray? = null
    @Volatile private var pastedClearOwed = false

    private fun phraseDigest(text: String): ByteArray =
        java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))

    internal fun notePastedPhrase(text: String?) {
        pastedDigest = text?.takeIf { it.isNotEmpty() }?.let(::phraseDigest)
        pastedClearOwed = false
    }

    internal fun forgetPastedPhrase() {
        pastedDigest = null
        pastedClearOwed = false
    }

    internal fun clearImportPastedClip() {
        val d = pastedDigest ?: return
        val cm = app.getSystemService(android.content.ClipboardManager::class.java)
        val clip = runCatching { cm?.primaryClip }.getOrNull()
        if (cm == null || clip == null) {
            pastedClearOwed = true
            return
        }
        val now = runCatching { clip.getItemAt(0)?.coerceToText(app)?.toString() }.getOrNull()
        if (now != null && java.security.MessageDigest.isEqual(phraseDigest(ImportPhrase.pasted(now).text), d)) runCatching { cm.clearPrimaryClip() }
        forgetPastedPhrase()
    }

    private fun retryPastedClip() {
        if (!pastedClearOwed) return
        clearImportPastedClip()
        if (pastedClearOwed) forgetPastedPhrase()
    }

    internal fun takeImportOpened(): Long? = onboarding.takeOpened()

    internal fun consumeImportStep(step: WalletOnboarding.ImportStep) = onboarding.consumeStep(step)

    internal val importPlan: StateFlow<WalletOnboarding.ImportPlan?> get() = onboarding.importPlan

    internal fun startImport() = onboarding.startImport()

    private val _importNotice = MutableStateFlow<String?>(null)
    internal val importNotice: StateFlow<String?> get() = _importNotice

    internal fun noteImportNotice(text: String) {
        _importNotice.value = text
    }

    internal fun consumeImportNotice() {
        _importNotice.value = null
    }

    private fun backToImport(nav: Nav, notice: String?) {
        _importNotice.value = notice
        if (nav.top is Route.Work) nav.openImport(replace = true)
    }

    internal fun submitImport(nav: Nav, activity: Activity, name: String? = null, replace: Long? = null) {
        val text = nav.commit(Route.Work(Route.WorkKind.IMPORT)) ?: return
        val phrase = ImportPhrase.parse(text, FlickCore.wordlist.toHashSet()).counted.joinToString(" ")
        _importNotice.value = null
        scope.launch(Dispatchers.Main) {
            if (importPhrase(phrase, replace) != ImportResult.Ok) return@launch backToImport(nav, AppText(R.string.import_invalid))
            when (val s = savePending(activity, name)) {
                SaveResult.Ok -> startImport()
                SaveResult.Cancelled -> { discardPending(); backToImport(nav, null) }
                is SaveResult.Failed -> { discardPending(); backToImport(nav, s.message) }
            }
        }
    }

    internal fun submitAddAccount(nav: Nav, activity: Activity, groupId: Long) {
        nav.commit(Route.Work(Route.WorkKind.ADD_ACCOUNT)) ?: return
        _importNotice.value = null
        scope.launch(Dispatchers.Main) {
            var r = addAccount(groupId)
            if (r == AccountAdd.NeedsAuth) r = addAccountWithAuth(activity, groupId)
            if (r is AccountAdd.Added) {
                clearImportPastedClip()
                nav.reset(Route.Home)
            } else {
                backToImport(nav, null)
            }
        }
    }

    internal suspend fun runImport() = onboarding.runImport()

    internal fun abandonImportCheck(): Job = onboarding.abandonCheck()

    internal fun startCommit() = onboarding.startCommit()

    internal suspend fun commitImport(): ImportFinish = onboarding.commitImport()

    internal suspend fun leaveImport(): WalletOnboarding.Leave = onboarding.leaveImport()

    internal fun startLeave(then: (WalletOnboarding.Leave) -> Unit): Job = scope.launch {
        val l = leaveImport()
        withContext(Dispatchers.Main) {
            if (l is WalletOnboarding.Leave.Abandoned && l.first) forgetPastedPhrase()
            then(l)
        }
    }

    internal suspend fun completeOwedImports() = onboarding.completeOwedImports()

    internal suspend fun cleanAbandonedImports() = onboarding.cleanAbandonedImports()

    private suspend fun importsOnOpen() {
        withContext(Dispatchers.Main) { retryPastedClip() }
        retryOwedWalletWrites()
        onboarding.cleanAbandonedImports()
        onboarding.completeOwedImports()
    }

    private suspend fun importCheck(list: List<String>): List<ScannedAccount> = importScan.scanner?.invoke(list) ?: liveSync.sync.scanAccounts(list)

    internal var importCommitHook: (suspend (String) -> Unit)?
        get() = onboarding.commitHook
        set(v) { onboarding.commitHook = v }

    suspend fun finishImport(): Boolean = finishImportResult() is ImportFinish.Opened

    private val importScan: ImportScan by lazy {
        ImportScan(accounts, { liveSync.sync }, pool)
    }

    internal val importFound: StateFlow<ImportScan.Found?> get() = importScan.found
    fun dismissImportFound() = importScan.dismissFound()

    internal suspend fun runImportScans() = importScan.runOwed(wait = true)

    internal var importAddHook: (suspend (Int) -> Unit)?
        get() = importScan.addHook
        set(v) { importScan.addHook = v }

    internal var importScanner: (suspend (List<String>) -> List<ScannedAccount>)?
        get() = importScan.scanner
        set(v) { importScan.scanner = v }

    @Volatile
    var backupGroup: Long? = null
        private set

    private val plainLeaves = java.util.concurrent.atomic.AtomicInteger()

    suspend fun startBackup(activity: Activity, groupId: Long): PhraseReveal {
        val leaves = plainLeaves.get()
        val r = revealPhrase(activity, groupId)
        if (r is PhraseReveal.Words && plainLeaves.get() != leaves) return PhraseReveal.Cancelled
        if (r is PhraseReveal.Words) backupGroup = groupId
        return r
    }

    fun dropBackup() {
        backupGroup = null
    }

    suspend fun finishBackup() {
        val g = backupGroup ?: return
        backupGroup = null
        backupWriteHook?.invoke()
        markBackedUp(g)
    }

    @Volatile internal var backupWriteHook: (suspend () -> Unit)? = null

    internal fun finishBackupAfterLeaving(): kotlinx.coroutines.Job = scope.launch { finishBackup() }

    private val backedUpOwed = java.util.concurrent.ConcurrentHashMap<Long, String>()

    private suspend fun markBackedUp(groupId: Long) {
        try {
            accounts.groups.markBackedUp(groupId)
            backedUpOwed.remove(groupId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            val groupAddress = accounts._walletList.value.firstOrNull { it.groupId == groupId }?.groupAddress
            if (groupAddress != null) backedUpOwed[groupId] = groupAddress
            val next = if (groupAddress != null) "retried when Home opens" else "not retried (wallet not listed)"
            android.util.Log.w("FlickAccounts", "backup: passed check not written (${e.javaClass.simpleName}); $next")
        }
    }

    internal suspend fun retryOwedWalletWrites() {
        onboarding.retryNewWalletWrites()
        val listed = accounts._walletList.value.mapNotNull { e -> e.groupId?.let { it to e.groupAddress } }
        for ((g, p) in backedUpOwed.toList()) if ((g to p) in listed) markBackedUp(g) else if (listed.any { it.first == g }) backedUpOwed.remove(g, p)
    }

    fun markReminded(groupId: Long) {
        scope.launch { runCatching { accounts.groups.markReminded(groupId) } }
    }

    private suspend fun activateNew(id: Long, gen: Long, unlock: Boolean = true) {
        onboarding.clearPendingId()
        for (chain in ChainReady.KEYS.keys) {
            if (runCatching { keyFill.keyMissing(chain) }.getOrDefault(true)) ChainReady.set(prefs, chain, false)
        }
        activateNewReadGateForTest?.invoke()
        val rows = wallets.listAt()
        accounts.publish(rows)
        val e = rows.list.firstOrNull { it.id == id && it.gen == gen }?.let(accounts::shown) ?: return
        val prev = accounts._wallet.value?.id
        activateGateForTest?.invoke()
        val active = withContext(Dispatchers.Main) {
            setActive(e, prev, readNow = true).also { if (it && unlock) _locked.value = false }
        }
        if (!active) return
        accounts.watchWalletList()
        runCatching { SyncJobs.ensureScheduled(app) }
        notifier.watch(scope)
    }

    fun switchTo(id: Long) {
        if (id == accounts._wallet.value?.id) return
        val e = accounts._walletList.value.firstOrNull { it.id == id && it.saved } ?: return
        setActive(e, accounts._wallet.value?.id)
        runCatching { notifier.clearWallet(id) }
        launchRefresh(id, manual = false)
        scope.launch(Dispatchers.Main) { runCatching { activityList.scrollToItem(0) } }
    }

    private fun setActive(e: WalletEntry, previous: Long?, readNow: Boolean = false): Boolean {
        val info = accounts.activate(e) { cur, i ->
            homeState.showCachedSnapshot(cur)
            keys.onActiveChanged(i.id)
        } ?: return false
        if (info.id != previous) dismissConfirmed()
        hist.cancelRequestNotFor(info.id)
        hist.clearNoticeNotFor(info.id)
        ActiveWallet.write(prefs, e.id, previous?.takeIf { it != e.id })
        sends.endSend()
        prefetchSnapshots()
        switchWork.incrementAndGet()
        scope.launch {
            keys.loadKeyFlag()
            if (accounts._wallet.value !== info) return@launch
            if (!liveSync.liveStarted) {
                liveSync.sync
                withContext(Dispatchers.Main) { liveSync.startLive() }
            } else {
                liveSync.syncWallets()
                if (!device.online.value) return@launch
                hist.requestSwipeCatchUp(info.id)
                if (accounts._wallet.value !== info) return@launch
                launchRefresh(info.id, manual = readNow)
                hist.restartHistory()
            }
        }.invokeOnCompletion {
            switchWorkEnded.incrementAndGet()
            switchWork.decrementAndGet()
        }
        return true
    }

    @androidx.annotation.VisibleForTesting
    internal fun switchWorkEndedForTest(): Long = switchWorkEnded.get()

    @androidx.annotation.VisibleForTesting
    internal fun readsBusyForTest(): String? {
        val switching = switchWork.get()
        val refreshing = liveSync.refreshActive.value
        val jobs = liveSync.engineOrNull?.activeJobKinds().orEmpty() - "history"
        val tickets = !liveSync.ethQuiet
        return if (switching == 0 && refreshing.isEmpty() && jobs.isEmpty() && !tickets) null
        else "switch work $switching, refreshing $refreshing, engine jobs $jobs, eth tickets $tickets"
    }

    suspend fun allCounterparties(chain: ChainKind = ChainKind.ETH): List<Counterparty> = accounts.allCounterparties(chain)

    val walletGroups: StateFlow<List<WalletGroup>> get() = accounts.walletGroups
    val pooledCounts: kotlinx.coroutines.flow.Flow<Map<Long, Int>> get() = accounts.pooledCounts

    val newAccounts: StateFlow<Set<Long>> get() = pool.newAccounts
    fun fillPool(accountId: Long, secret: WalletSecret): Job? = pool.fillPool(accountId, secret)
    internal suspend fun awaitPoolFills() = pool.awaitPoolFills()

    sealed interface AccountAdd {
        data class Added(val id: Long) : AccountAdd
        data object NeedsAuth : AccountAdd
        data object Cancelled : AccountAdd
        data class Duplicate(val name: String) : AccountAdd
        data class Failed(val message: String) : AccountAdd
    }

    suspend fun addAccount(groupId: Long, activate: Boolean = true): AccountAdd {
        var r: AccountAdd? = null
        try {
            return pool.addAccount(groupId, activate).also { r = it }
        } finally {
            if (r != AccountAdd.NeedsAuth) accountAddsEndedCount.incrementAndGet()
        }
    }

    private val accountAddsEndedCount = java.util.concurrent.atomic.AtomicInteger()

    internal val accountAddsEnded: Int get() = accountAddsEndedCount.get()
    suspend fun addAccountWithAuth(activity: Activity, groupId: Long, activate: Boolean = true, subtitle: String? = null): AccountAdd =
        try { pool.addAccountWithAuth(activity, groupId, activate, subtitle) } finally { accountAddsEndedCount.incrementAndGet() }

    enum class HideOutcome { HIDDEN, ACTIVE, LAST_SHOWN, SEND_IN_FLIGHT, NOT_FOUND }

    suspend fun hideAccount(id: Long): HideOutcome = scope.async { hideNow(id) }.await()

    private suspend fun hideNow(id: Long): HideOutcome {
        if (id == accounts._wallet.value?.id) {
            val list = accounts._walletList.value
            val e = list.firstOrNull { it.id == id } ?: return HideOutcome.NOT_FOUND
            if (WalletSheet.order(list).count { it.groupId == e.groupId } <= 1) return HideOutcome.LAST_SHOWN
            val address = e.address
            if (address != null && accounts.hasSendInProgress(id, address)) return HideOutcome.SEND_IN_FLIGHT
            val next = WalletSheet.switchTarget(list, id, ActiveWallet.previous(prefs)) ?: return HideOutcome.LAST_SHOWN
            withContext(Dispatchers.Main) { switchTo(next.id) }
        }
        return accounts.hideAccount(id)
    }

    data class RemovedAccount(val id: Long, val groupId: Long, val index: Int, val name: String, val position: Long, val wasActive: Boolean, val nameN: Int? = null, val nameAuto: Boolean = false)

    sealed interface AccountRemove {
        data class Removed(val account: RemovedAccount) : AccountRemove
        data object NotRemovable : AccountRemove
        data object NotFound : AccountRemove
    }

    suspend fun removeAccount(id: Long): AccountRemove = startRemove(id).await()

    fun startRemove(id: Long): kotlinx.coroutines.Deferred<AccountRemove> = scope.async { removal.removeAccount(id) }

    suspend fun restoreAccount(r: RemovedAccount): AccountAdd = scope.async { pool.restoreAccount(r) }.await()

    fun undoRemove(removal: kotlinx.coroutines.Deferred<AccountRemove>): kotlinx.coroutines.Deferred<AccountAdd?> =
        scope.async { (removal.await() as? AccountRemove.Removed)?.let { pool.restoreAccount(it.account) } }

    suspend fun showAccount(id: Long) {
        withContext(Dispatchers.IO) {
            groups.show(id)
            accounts.reloadList()
        }
        liveSync.syncWallets()
        accounts.addressOf(id)?.let { address -> scope.launch { hist.shown(id, address) } }
        launchRefresh(id)
    }

    suspend fun renameAccount(id: Long, name: String): WalletRules.NameCheck = accounts.renameAccount(id, name)
    suspend fun renameWallet(groupId: Long, name: String): WalletRules.NameCheck = accounts.renameWallet(groupId, name)
    suspend fun reorderWallets(ids: List<Long>): Boolean = accounts.reorderWallets(ids)
    fun keysMatch(id: Long): Boolean = accounts.keysMatch(id)

    fun watchOnly(id: Long): Boolean = gate.watchOnly(id)

    fun watchGroup(groupId: Long): Boolean = accounts._walletList.value.any { it.groupId == groupId && it.watch }
    suspend fun rename(name: String): WalletRules.NameCheck = accounts.rename(name)

    fun republishNames() = accounts.republish()

    suspend fun activeWalletHasFunds(): Boolean = removal.activeWalletHasFunds()
    suspend fun walletHasFunds(groupId: Long): Boolean = removal.walletHasFunds(groupId)
    suspend fun walletHasSendInProgress(groupId: Long): Boolean = removal.walletHasSendInProgress(groupId)
    suspend fun activeHasFunds(): Boolean = removal.activeHasFunds()

    suspend fun revealPhrase(activity: Activity, groupId: Long? = null, subtitle: String? = null): PhraseReveal = keys.revealPhrase(activity, groupId, subtitle)

    internal val promptsAsked get() = auth.promptsAsked

    suspend fun promptPresence(@Suppress("UNUSED_PARAMETER") activity: Activity, title: String): Auth.Result =
        gate.unlock(title)?.let { it.close(); Auth.Result.Ok(null) } ?: Auth.Result.Cancelled

    private val drain by lazy {
        SessionDrain(work, database.value, engineClock, { registry.value.stop() }, { registry.value.awaitIdle() })
    }

    fun close() {
        drain.close()
        ResumeGrace.shared.resetForTest()
    }
    internal val closed get() = drain.closed
    internal suspend fun sendOperation(block: suspend () -> Unit) = drain.operation("send") {
        withContext(Dispatchers.Main.immediate) { block() }
    }

    internal fun stopWork(): Job {
        work.cancel()
        return work
    }

    internal fun engineSharedLanePaused(): Boolean? = liveSync.engineOrNull?.sharedLanePaused

    internal fun liveStartedForTest(): Boolean = liveSync.liveStarted
    internal fun liveModeForTest(): app.flickwallet.data.live.LiveMode = liveSync._liveState.value.mode

    internal fun cachedEngineAddress(id: Long): String? = liveSync.engineOrNull?.walletAddress(id)

    @androidx.annotation.VisibleForTesting
    @Suppress("VisibleForTests")
    internal var removeHook: (suspend (String) -> Unit)?
        get() = removal.removeHook
        set(value) { removal.removeHook = value }

    internal val walletGone = MutableStateFlow(0L)

    internal fun noteWalletGone() { walletGone.value += 1 }

    sealed interface RemoveResult {
        data class Removed(val name: String) : RemoveResult

        data object Wiped : RemoveResult

        data object AlreadyGone : RemoveResult

        data object OtherWalletPending : RemoveResult

        data object NotRemoved : RemoveResult
    }

    suspend fun hasSendInProgress(id: Long, address: String): Boolean = accounts.hasSendInProgress(id, address)

    suspend fun removeActive(): RemoveResult = removal.removeActive()

    fun activeWalletAccounts(): List<WalletEntry> = accounts.activeWalletAccounts()

    fun walletAccounts(groupId: Long): List<WalletEntry> = accounts.walletAccounts(groupId)

    suspend fun removeWalletGroup(groupId: Long): RemoveResult = removal.removeWalletGroup(groupId)
    suspend fun removeWallet() = removal.removeWallet()

    @androidx.annotation.VisibleForTesting
    internal suspend fun removeWalletForTest(wipe: app.flickwallet.core.security.SecretWipe) =
        removal.wipeEverything(ownServers = true, wipeOverride = wipe)
}
