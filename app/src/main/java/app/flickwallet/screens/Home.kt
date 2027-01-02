package app.flickwallet.screens

import app.flickwallet.nav.openRekey
import app.flickwallet.R
import app.flickwallet.data.store.WalletRules
import app.flickwallet.model.AppText
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.pageLeft
import androidx.compose.ui.semantics.pageRight
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import app.flickwallet.auth.Auth
import app.flickwallet.data.format.AssetLine
import app.flickwallet.data.model.linesBeforeKey
import app.flickwallet.data.snapshot.UiSnapshot
import app.flickwallet.model.AppModel
import app.flickwallet.model.HomeUi
import app.flickwallet.model.RowUi
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Heading
import app.flickwallet.ui.Icons
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.Screen
import app.flickwallet.ui.SecondaryButton
import app.flickwallet.ui.Section
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.Sheet
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors


import app.flickwallet.LocalPull
import app.flickwallet.core.ChainKind
import app.flickwallet.core.NetworkOrder
import app.flickwallet.data.format.forAsset
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.AssetSort
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.model.PadKind
import app.flickwallet.model.PadRequest
import app.flickwallet.model.RefreshStates
import app.flickwallet.model.SendOff
import app.flickwallet.model.SendReason
import app.flickwallet.model.SendReasons
import app.flickwallet.model.StatusChip
import app.flickwallet.model.StatusChips
import app.flickwallet.model.WalletSheet
import app.flickwallet.ui.CoinIcon
object HomeTags {
    const val VALUE_PENDING = "value-pending"
    const val ASSETS_CARD = "assets-card"
    const val RECENT_CARD = "recent-card"
    const val ZERO_TOGGLE = "assets-zero-toggle"
}

@Composable
fun LockScreen(model: AppModel, activity: Activity, req: PadRequest = remember { PadRequest(PadKind.UNLOCK, PinText.UNLOCK_TITLE) }) {
    LaunchedEffect(req) {
        val key = req.awaitKey() ?: return@LaunchedEffect
        model.unlockWith(activity, key, req.byFingerprint)
    }
    PadHost(req, model, activity)
}

@Composable
fun HomeScreen(nav: Nav, model: AppModel, startSnapshot: UiSnapshot?, activity: Activity) {
    val listUnavailable by model.listUnavailable.collectAsStateWithLifecycle()
    if (listUnavailable) {
        val retrying by model.walletListRetrying.collectAsStateWithLifecycle()
        val failures by model.walletListRetryFailures.collectAsStateWithLifecycle()
        Screen(pane = AppText(R.string.home_pane), scroll = false, gradient = true) {
            WalletListUnavailable(onRetry = model::requestWalletListRetry, retrying = retrying, failures = failures)
        }
        return
    }
    val pull = LocalPull.current
    val scope = rememberCoroutineScope()
    val groups by model.walletGroups.collectAsStateWithLifecycle()
    var reminder by remember { mutableStateOf<Long?>(null) }
    val ui by model.home.collectAsStateWithLifecycle()
    var sheet by remember { mutableStateOf(false) }
    val switched by model.activeSnapshot.collectAsStateWithLifecycle()
    val wallet by model.wallet.collectAsStateWithLifecycle()
    val shownGen by model.shownGen.collectAsStateWithLifecycle()
    val snapshot = switched ?: startSnapshot?.takeIf { s ->
        shownGen == app.flickwallet.Startup.GEN && wallet.let { w ->
            w == null || (w.gen == app.flickwallet.Startup.GEN && (s.address.isEmpty() || s.address.equals(w.address, ignoreCase = true)))
        }
    }
    var wallets by remember { mutableStateOf(false) }
    val locked by model.locked.collectAsStateWithLifecycle()
    LaunchedEffect(locked) { if (locked) wallets = false }
    val h = ui?.takeIf { u -> wallet?.let { w -> u.walletId == w.id && u.walletGen == w.gen } == true }
    val recentOf by model.recent.collectAsStateWithLifecycle()
    val recent = recentOf?.takeIf { it.first == wallet?.id }?.second
    val sortPref by model.assetSort.collectAsStateWithLifecycle()
    val display by model.display.collectAsStateWithLifecycle()
    val historyNotice by model.historyNotice.collectAsStateWithLifecycle()
    val shownHistoryNotice = historyNotice?.takeIf { it.walletId == wallet?.id }
    LaunchedEffect(shownHistoryNotice?.episode) {
        val notice = shownHistoryNotice ?: return@LaunchedEffect
        kotlinx.coroutines.delay(4_000)
        model.dismissHistoryNotice(notice.episode)
    }
    var warmActivity by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; warmActivity = true }
    if (warmActivity) model.activityAll.collectAsStateWithLifecycle()
    val walletList by model.walletList.collectAsStateWithLifecycle()
    val usable = WalletSheet.order(walletList, keep = wallet?.id)
    val activeIndex = usable.indexOfFirst { it.id == wallet?.id }.coerceAtLeast(0)
    val activeEntry = usable.firstOrNull { it.id == wallet?.id } ?: usable.firstOrNull()
    val pages = homePages(usable.map { it.id }, activeEntry?.id)
    val here = pages.indexOf(HomePage(activeEntry?.id)).coerceAtLeast(0)
    val pagesNow by androidx.compose.runtime.rememberUpdatedState(pages)
    val tabPager = androidx.compose.foundation.pager.rememberPagerState(initialPage = here) { pagesNow.size }
    val swiped = remember { booleanArrayOf(false) }
    LaunchedEffect(tabPager) {
        launch {
            tabPager.interactionSource.interactions.collect { if (it is androidx.compose.foundation.interaction.DragInteraction.Start) swiped[0] = true }
        }
        androidx.compose.runtime.snapshotFlow { tabPager.settledPage to tabPager.isScrollInProgress }.collect { (p, scrolling) ->
            if (scrolling || !swiped[0]) return@collect
            swiped[0] = false
            val page = pagesNow.getOrNull(p) ?: return@collect
            if (page.walletId != null && page.walletId != model.wallet.value?.id) model.switchTo(page.walletId)
        }
    }
    val dragging by tabPager.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(activeEntry?.id, pages.size) {
        val t = pagesNow.indexOf(HomePage(activeEntry?.id))
        if (t < 0 || dragging || tabPager.targetPage == t && !tabPager.isScrollInProgress) return@LaunchedEffect
        tabPager.scrollToPage(t)
    }
    val (activeStatus, activeChip) = rememberScreenChip(model, null)
    val reason = homeSendReason(h?.sendReason, activeChip?.takeIf { activeStatus?.online == false }) ?: if (h == null && snapshot == null) SendOff(SendReason.LOADING) else null
    LaunchedEffect(Unit) { model.readOnScreenOpen() }
    val gone by model.walletGone.collectAsStateWithLifecycle()
    if (gone > 0) LaunchedEffect(gone) { try { kotlinx.coroutines.delay(4_000) } finally { model.walletGone.compareAndSet(gone, 0) } }
    val goneText = if (gone > 0) AppText(R.string.wallet_remove_gone) else null
    var sendSnack by remember { mutableStateOf<Pair<String, Int>?>(null) }
    LaunchedEffect(sendSnack) { if (sendSnack != null) { kotlinx.coroutines.delay(4_000); sendSnack = null } }
    val removed by model.removed.collectAsStateWithLifecycle()
    removed?.let { r ->
        LaunchedEffect(r) {
            kotlinx.coroutines.delay(4_000)
            model.removed.compareAndSet(r, null)
        }
    }
    val found by model.importFound.collectAsStateWithLifecycle()
    found?.let { f -> LaunchedEffect(f.seq) { kotlinx.coroutines.delay(UNDO_MS); model.dismissImportFound() } }
    val foundText = found?.let { if (it.count == 1) AppText(R.string.home_found_one) else AppText(R.string.home_found_many, it.count) }
    val confirmed by model.confirmedSnack.collectAsStateWithLifecycle()
    val confirmedText = confirmed?.let { app.flickwallet.notify.NotifyText.confirmed(it) }
    val snack = sendSnack?.first ?: removed?.let { AppText(R.string.home_removed, it.name) } ?: shownHistoryNotice?.text ?: foundText ?: confirmedText
    val foundShown = foundText != null && sendSnack == null && removed == null && shownHistoryNotice?.text == null
    val snackAction = if (foundShown) SnackAction(AppText(R.string.home_show)) {
        model.dismissImportFound()
        wallets = true
    } else null
    val endPad = remember { androidx.compose.runtime.mutableIntStateOf(0) }
    Screen(
        pane = AppText(R.string.home_pane),
        scroll = false,
        gradient = true,
    ) {
        val snapshotName = snapshot?.let { s ->
            when {
                s.walletN > 0 -> app.flickwallet.model.GeneratedNames.shown(WalletRules.NameKind.WALLET, s.walletN)
                s.wallet.isNotEmpty() -> s.wallet
                s.nameN > 0 -> app.flickwallet.model.GeneratedNames.shown(WalletRules.NameKind.ACCOUNT, s.nameN)
                else -> s.name.takeIf { it.isNotEmpty() }
            }
        }
        val shown = model.observedNames()
        val names = usable.map { shown.of(it) }.ifEmpty { listOf(wallet?.let { shown.of(it.id) } ?: snapshotName ?: wallet?.name ?: app.flickwallet.model.GeneratedNames.shown(WalletRules.NameKind.ACCOUNT, 1)) }
        WalletBar(
            names = names,
            active = activeIndex.coerceAtMost(names.lastIndex),
            position = { walletPosition(pagesNow, usable.map { it.id }, tabPager.currentPage + tabPager.currentPageOffsetFraction, activeIndex) },
            onName = {
                android.os.Trace.beginAsyncSection("tap:sheet", 0)
                wallets = true
            },
            onSettings = { android.os.Trace.beginAsyncSection("tap:settings", 0); nav.push(Route.Settings) },
            onStep = { by -> usable.getOrNull((activeIndex + by).coerceIn(0, usable.lastIndex))?.let { model.switchTo(it.id) } },
            testnet = testnetPill(model.net.testnetRowValue),
        )
        val walletPage: @Composable (WalletEntry?) -> Unit = { e ->
        val isActive = e == null || (e.id == wallet?.id && e.gen == wallet?.gen)
        val h: HomeUi? = if (e?.saved != true) h else androidx.compose.runtime.key(e.id, e.gen) {
            val first = remember(e.id, e.gen) { model.cachedHome(e.id, e.gen) }
            remember(e.id, e.gen) { model.homeOf(e.id, e.address, e.gen) }.collectAsStateWithLifecycle(first).value
                ?.takeIf { it.walletId == e.id && it.walletGen == e.gen }
        }
        val snapshot = if (isActive) snapshot else e?.id?.let { model.cachedSnapshot(it) }
        val recent: List<RowUi>? = if (e?.saved != true) recent else androidx.compose.runtime.key(e.id, e.gen) {
            remember(e.id, e.gen) { model.recentOf(e.id, e.address) }.collectAsStateWithLifecycle(null).value
        }
        val newIds by model.newAccounts.collectAsStateWithLifecycle()
        val pageTimes by model.checked.times.collectAsStateWithLifecycle()
        val fresh = e != null && e.id in newIds && pageTimes[e.id] == null
        val tronAddresses by model.tronAddresses.collectAsStateWithLifecycle()
        val solana = model.solanaAddresses.collectAsStateWithLifecycle().value[e?.id ?: wallet?.id]
        val tronAddr = tronAddresses[e?.id ?: wallet?.id]
        val lineChains = e?.takeIf { it.watch }?.target?.let { listOf(it.chain) } ?: NetworkOrder.DISPLAY.filter { c ->
            c.linesBeforeKey || (c == ChainKind.BNB && model.coreNetwork == app.flickwallet.core.Network.MAINNET) || (c == ChainKind.SOLANA && solana != null) || (c == ChainKind.TRON && tronAddr != null)
        }
        val addressOnly = e?.takeIf { it.watch }?.target?.let { app.flickwallet.model.WatchChecks.addressOnly(it) } == true
        val face = RowFace.home(e?.watch == true)
        val watched = e?.takeIf { it.watch }?.target?.chain
        val fs = LocalConfiguration.current.fontScale
        val scroll = rememberScrollState()
        val refreshing = isActive && h?.refreshing == true
        PullRefreshBox(refreshing = refreshing, onRefresh = { pull() }, Modifier.fillMaxSize(), enabled = isActive && h != null, busyDisc = false) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
        val label = h?.view?.totalLabel ?: snapshot?.totalLabel ?: AppText(R.string.home_total)
        val total = h?.view?.total ?: snapshot?.total
        val tappable = h != null && isActive
        val pageId = e?.id ?: wallet?.id
        val end by model.refreshEnds.collectAsStateWithLifecycle()
        val pageStatus = if (pageId == null) null else androidx.compose.runtime.key(pageId) {
            remember(pageId) { model.walletStatusOf(pageId) }
                .collectAsStateWithLifecycle(activeStatus?.takeIf { it.walletId == pageId }).value
        }
        val modelChip = StatusChips.chip(pageStatus, null)
        val pageChip = rememberHeldChip(modelChip, pageId)
        val btcFirst by model.btc.firstReads.collectAsStateWithLifecycle()
        val first = HomeFirstRead.of(fresh, pageId != null && pageId in btcFirst, h?.view?.loading, h?.view?.total, total, pageChip.takeIf { h != null || snapshot != null })
        val dash = first.dash
        HomeBalanceBlock(
            total = first.total,
            label = label, fresh = dash,
            chip = first.chip,
            end = end?.takeIf { it.walletId == pageId },
            endChip = { StatusChips.chip(pageStatus, null)?.takeIf { !it.arc } },
            onOpen = if (tappable) ({ sheet = true }) else null,
            onRefresh = { pull() },
            modifier = Modifier.layout { m, c ->
                val p = m.measure(c)
                layout(p.width, (pinnedBaseDp(fs) - ASSETS_PULL).dp.roundToPx()) { p.place(0, 0) }
            },
        )
        val pageGroup = e?.groupId
        if (pageGroup != null && groups.any { it.id == pageGroup && it.backupOwed }) {
            Gap(ASSETS_PULL.dp)
            BackupCard { if (isActive) scope.launch { beginBackup(nav, model, activity, pageGroup, Route.BackupEnd.HOME) } }
        }
        val pageReason = h?.sendReason ?: if (h == null && snapshot == null) SendReason.LOADING else null
        val invalid by model.keyInvalidated.collectAsStateWithLifecycle()
        val stranded by model.stranded.collectAsStateWithLifecycle()
        val helper = SendReasons.helper(pageReason)
            ?: if (invalid && isActive) SendReasons.helper(if (stranded) SendReason.KEY_OLD_PIN else SendReason.KEY_CHANGED) else null
        if (helper != null || (invalid && isActive)) {
            Box(Modifier.padding(horizontal = Shapes.homeAxis - Shapes.gutter)) { Section {
                Gap(ASSETS_PULL.dp)
                helper?.let { Txt(it, T.uiRegular, colors.ink2); Gap(8.dp) }
                if (invalid && isActive) {
                    SecondaryButton(AppText(R.string.home_enter_phrase), { nav.openRekey() }, Modifier.fillMaxWidth())
                    Gap(8.dp)
                }
            } }
        }
        val rows = h?.view?.rows
        val prefKnown = sortPref ?: h?.pref
        val hiddenNow = prefKnown?.hidden.orEmpty()
        val placeholder = if (prefKnown == null) emptyList() else AssetId.of(model.net, lineChains).map { it.token }.distinct().filter { it !in hiddenNow }
        val snapNow = System.currentTimeMillis()
        val snapshotLines = if (prefKnown == null) emptyList() else snapshot?.assets?.filter { l -> l.asset.let { it == null || it == it.token } }.orEmpty()
        val loaded = rows != null && !dash && h?.view?.loading == false
        val liveZeros = AssetSort.home(
            prefKnown ?: AssetSort.Pref.DEFAULT,
            if (loaded && prefKnown != null) rows!! else emptyList(),
            { it.asset }, { it.underOne }, { it.amountKind },
        )
        val snapZeros = AssetSort.home(prefKnown ?: AssetSort.Pref.DEFAULT, snapshotLines, { it.asset }, { it.underOneAt(snapNow) }, { snapshotAmount(it) })
        val visible = liveZeros.rows
        val fromSnapshot = snapshot != null && h == null && !fresh
        val shownCount = when {
            loaded -> visible.size
            fromSnapshot -> snapZeros.rows.size
            else -> placeholder.size
        }
        val zeroToggle = when {
            loaded -> liveZeros.toggle
            fromSnapshot -> snapZeros.toggle
            else -> false
        }
        if (shownCount > 0) {
        AssetsHeader(
            showZero = if (zeroToggle) prefKnown?.showZero == true else null,
            onToggle = { model.updateAssetSort { it.copy(showZero = !it.showZero) } },
        )
        HomeCard(HomeTags.ASSETS_CARD) {
            if (dash) {
                placeholder.forEach { a ->
                    DashRow(face.name(a), face.coin(RowFace.own(a, watched)))
                }
            } else if (loaded) {
                visible.forEach { line ->
                    androidx.compose.runtime.key(line.asset) {
                        AssetRow(line.copy(asset = RowFace.own(line.asset, watched)), display.forAsset(line.asset), face, sub = if (addressOnly && line.asset == AssetId.BTC) app.flickwallet.model.AppText(R.string.watch_this_address_only) else null) { nav.push(Route.Asset(line.asset)) }
                    }
                }
            } else if (snapshot != null && h == null) {
                snapZeros.rows.forEach { a ->
                    val asset = a.asset ?: AssetId.entries.firstOrNull { it.symbol == symbolOf(a.name) } ?: AssetId.ETH
                    val line = AssetLine(asset, a.name, a.amount, a.inFlight, a.usd, java.math.BigInteger.ZERO)
                    AssetRow(line.copy(asset = RowFace.own(asset, watched)), display.forAsset(asset), face) {}
                }
            } else {
                placeholder.forEach { SkeletonRow(face.name(it), face.coin(RowFace.own(it, watched))) }
            }
        }
        }
        val bnb = bnbCoverage(model, pageId, e?.address ?: wallet?.address?.takeIf { e == null }, setOf(app.flickwallet.data.sync.BnbScope.TOKENS, app.flickwallet.data.sync.BnbScope.NATIVE))
        RecentPanel(pageId, if (fresh) emptyList() else recent, pageStatus, isActive, model.spinnerMemory, onSeeAll = { model.openActivity(nav) }, onRow = { nav.push(Route.TxDetail(it)) }, onRetry = { pull() }, fresh = fresh, bnb = bnb)
        Box(Modifier.fillMaxWidth().layout { m, c ->
            val pad = endPad.intValue
            val p = m.measure(androidx.compose.ui.unit.Constraints.fixed(c.maxWidth, pad))
            layout(c.maxWidth, pad) { p.place(0, 0) }
        })
        }
        WalletBarFade(scrolled = { scroll.value > 0 })
        }
        }
        val prompt = rememberNotifyPrompt(model)
        val update by model.updates.state.collectAsStateWithLifecycle()
        var updateCopied by remember { mutableStateOf(false) }
        val context = androidx.compose.ui.platform.LocalContext.current
        HomeDock(
            endPad = endPad,
            watchOnly = activeEntry?.watch == true,
            sendEnabled = reason == null,
            sendReason = reason?.text,
            receiveEnabled = !SendReasons.receiveOff(reason?.reason),
            onSend = {
                android.os.Trace.beginAsyncSection("tap:send", 0)
                nav.push(Route.Send())
            },
            onSendOff = { reason?.text?.let { r -> sendSnack = r to ((sendSnack?.second ?: 0) + 1) } },
            onReceive = {
                val g = activeEntry?.groupId?.let { id -> groups.firstOrNull { it.id == id } }
                if (g != null && g.backupOwed && !g.backupReminded) {
                    model.markReminded(g.id)
                    reminder = g.id
                } else {
                    nav.push(Route.Receive)
                }
            },
            snack = goneText ?: snack,
            onSnack = {
                when {
                    goneText != null -> model.walletGone.value = 0
                    sendSnack != null -> sendSnack = null
                    removed != null -> model.removed.value = null
                    shownHistoryNotice != null -> model.dismissHistoryNotice(shownHistoryNotice.episode)
                    foundText != null -> model.dismissImportFound()
                    else -> model.dismissConfirmed()
                }
            },
            snackAction = if (goneText != null) null else snackAction,
            snackTag = if (goneText != null) SettingsTags.REMOVE_BLOCKED_GONE else null,
            prompt = when {
                prompt.due -> ({ NotifyPromptBar(model, prompt) })
                update.banner != null -> ({
                    UpdateBanner(
                        update.banner.orEmpty(), updateCopied,
                        onUpdate = { if (!openSite(context)) updateCopied = true },
                        onClose = { model.updates.dismiss() },
                    )
                })
                else -> null
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            WalletPager(
                tabPager,
                enabled = !wallets && !sheet,
                key = { pagesNow.getOrNull(it)?.key ?: it },
                step = { forward ->
                    val i = usable.indexOfFirst { it.id == model.wallet.value?.id }
                    val to = usable.getOrNull(if (forward) i + 1 else i - 1)
                    if (i < 0 || to == null) false else { model.switchTo(to.id); true }
                },
            ) { p ->
                val page = pagesNow.getOrNull(p) ?: return@WalletPager
                (usable.firstOrNull { it.id == page.walletId } ?: activeEntry).let { e ->
                    androidx.compose.runtime.key(e?.id, e?.gen) { walletPage(e) }
                }
            }
        }
    }
    if (sheet && h != null) ScreenStatusSheet(model, null, activeChip, fromSend = false, onClose = { sheet = false }, onServers = {
        sheet = false
        nav.push(Route.Endpoints)
    }, onRefresh = {
        sheet = false
        pull()
    })
    reminder?.let { g ->
        ReceiveReminderSheet(
            onBackUp = {
                reminder = null
                scope.launch { beginBackup(nav, model, activity, g, Route.BackupEnd.RECEIVE) }
            },
            onReceive = {
                reminder = null
                nav.push(Route.Receive)
            },
            onClose = { reminder = null },
        )
    }
    if (wallets && !locked) {
        AccountsSheet(
            model,
            onClose = { wallets = false },
            onSwitch = { id ->
                wallets = false
                model.switchTo(id)
            },
            onEdit = {
                wallets = false
                nav.push(Route.EditAccounts)
            },
        )
    }
}

const val STATUS_LINE = "status-line"

internal fun homeSendReason(modelReason: SendReason?, chip: StatusChip?): SendOff? = when {
    modelReason != null && modelReason.key -> SendOff(modelReason)
    chip != null && chip.mark != null -> SendOff(null, chip.words)
    else -> modelReason?.let { SendOff(it) }
}

internal object HomeFirstRead {
    data class Shown(val total: String?, val dash: Boolean, val chip: StatusChip?, val partial: Boolean)

    fun of(fresh: Boolean, firstRead: Boolean, loading: Boolean?, stored: String?, total: String?, chip: StatusChip?): Shown {
        val shown = when {
            fresh && loading == false -> stored
            fresh -> null
            else -> total?.takeIf { loading != true }
        }
        if (fresh && shown == null) return Shown("—", dash = true, chip = chip, partial = false)
        val partial = shown != null && (fresh || firstRead)
        return Shown(shown, dash = false, chip = if (partial) chip?.copy(arc = true) ?: StatusChips.backgroundRead() else chip, partial = partial)
    }
}

@Composable
internal fun HomeBalanceBlock(
    total: String?,
    label: String,
    fresh: Boolean,
    chip: StatusChip?,
    modifier: Modifier = Modifier,
    end: RefreshStates.End? = null,
    endChip: () -> StatusChip? = { null },
    onOpen: (() -> Unit)?,
    onRefresh: () -> Unit = {},
) {
    val startTotal = remember { arrayOfNulls<String>(1) }
    val refreshing = chip?.arc == true
    LaunchedEffect(refreshing) { if (refreshing) startTotal[0] = total }
    BalanceHeader(
        modifier = modifier,
        total = total, label = label, fresh = fresh, status = chip, onOpen = onOpen, onRefresh = onRefresh,
        announcer = {
            RefreshAnnouncer(end, {
                RefreshStates.announcement(endChip()?.spoken, total?.takeIf { startTotal[0] != null && it != startTotal[0] })
            })
        },
    )
}

@Composable
internal fun WalletBarFade(scrolled: () -> Boolean) {
    val c = colors
    val yRoot = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val on = remember { androidx.compose.runtime.derivedStateOf(scrolled) }
    Box(
        Modifier.fillMaxWidth().height(WALLET_BAR_FADE)
            .onPlaced { yRoot.floatValue = it.positionInRoot().y }
            .drawWithCache {
                val y0 = yRoot.floatValue / density
                val from = pageColorAt(c.bgTop, c.bgBottom, y0)
                val to = pageColorAt(c.bgTop, c.bgBottom, y0 + WALLET_BAR_FADE.value)
                val fade = Brush.verticalGradient(listOf(from, to.copy(alpha = 0f)))
                onDrawBehind { if (on.value) drawRect(fade) }
            },
    )
}

const val REFRESH_ANNOUNCER = "refresh-announcer"

internal const val ANNOUNCE_GAP_MS = 150L
internal const val ANNOUNCE_CLEAR_MS = 4_000L

@Composable
internal fun RefreshAnnouncer(end: RefreshStates.End?, message: (Boolean) -> String, modifier: Modifier = Modifier) {
    var text by remember { mutableStateOf("") }
    val seen = remember { longArrayOf(end?.seq ?: -1L) }
    val say by androidx.compose.runtime.rememberUpdatedState(message)
    LaunchedEffect(end?.seq) {
        val e = end ?: return@LaunchedEffect
        if (e.seq == seen[0]) return@LaunchedEffect
        seen[0] = e.seq
        text = ""
        kotlinx.coroutines.delay(ANNOUNCE_GAP_MS)
        text = say(e.ok)
        kotlinx.coroutines.delay(ANNOUNCE_CLEAR_MS)
        text = ""
    }
    val said = text
    Box(
        modifier.size(1.dp).testTag(REFRESH_ANNOUNCER).semantics {
            liveRegion = LiveRegionMode.Polite
            if (said.isNotEmpty()) contentDescription = said
        },
    )
}

internal fun snapshotAmount(a: UiSnapshot.AssetLine): AssetSort.Amount = a.kind ?: when {
    a.inFlight.isNotEmpty() || a.amount.none { it.isDigit() } -> AssetSort.Amount.UNKNOWN
    zeroAmount(a.amount) -> AssetSort.Amount.ZERO
    else -> AssetSort.Amount.POSITIVE
}

internal fun symbolOf(name: String) =
    AssetId.entries.firstOrNull { HomeFormat.name(it) == name }?.symbol ?: name

@Composable
private fun DashRow(name: String, symbol: String, network: String? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = Shapes.cardPad, vertical = 8.dp)
            .clearAndSetSemantics { contentDescription = AppText(R.string.home_not_read, network?.let { n -> AppText(R.string.asset_on_network, name, n) } ?: name) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoinIcon(symbol)
        Spacer(Modifier.width(12.dp))
        AssetName(name, network, Modifier.weight(1f))
        Txt("—", T.body, colors.ink3)
    }
}

@Composable
private fun SkeletonRow(name: String, symbol: String, network: String? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = Shapes.cardPad, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        CoinIcon(symbol)
        Spacer(Modifier.width(12.dp))
        Column {
            AssetName(name, network)
            Gap(6.dp)
            Box(Modifier.width(140.dp).height(14.dp).clip(RoundedCornerShape(4.dp)).background(colors.skeleton))
        }
    }
}

@Composable
internal fun WalletPager(
    state: androidx.compose.foundation.pager.PagerState,
    enabled: Boolean,
    key: (Int) -> Any,
    step: ((forward: Boolean) -> Boolean)? = null,
    page: @Composable (Int) -> Unit,
) {
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val actions = if (step == null || !enabled) Modifier else Modifier.semantics {
        pageRight { step(!rtl) }
        pageLeft { step(rtl) }
        scrollBy { x, _ -> if (x == 0f) false else step((x > 0f) != rtl) }
    }
    var warm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; warm = true }
    val vc = androidx.compose.ui.platform.LocalViewConfiguration.current
    val wide = remember(vc) { object : androidx.compose.ui.platform.ViewConfiguration by vc { override val touchSlop: Float get() = vc.touchSlop * 2 } }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalViewConfiguration provides wide) {
        androidx.compose.foundation.pager.HorizontalPager(
            state = state,
            modifier = actions.fillMaxSize().testTag(WalletTags.PAGER),
            key = key,
            beyondViewportPageCount = if (warm) 1 else 0,
            pageSpacing = 16.dp,
            userScrollEnabled = enabled,
            overscrollEffect = null,
        ) { p ->
            val hidden = Modifier.clearAndSetSemantics { }
            androidx.compose.foundation.layout.Box(if (p == state.settledPage) Modifier else hidden) {
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalViewConfiguration provides vc) { page(p) }
            }
        }
    }
}

internal data class HomePage(val walletId: Long?) {
    val key: String get() = "$walletId"
}

internal fun homePages(walletIds: List<Long>, active: Long?): List<HomePage> =
    if (active in walletIds) walletIds.map { HomePage(it) } else listOf(HomePage(active))

internal fun walletPosition(pages: List<HomePage>, walletIds: List<Long>, at: Float, activeIndex: Int): Float {
    fun index(p: Int) = pages.getOrNull(p)?.walletId?.let { id -> walletIds.indexOf(id).takeIf { it >= 0 } } ?: activeIndex
    val a = kotlin.math.floor(at).toInt()
    val f = at - a
    val from = index(a)
    val to = index(a + 1)
    return from + f * (to - from)
}
