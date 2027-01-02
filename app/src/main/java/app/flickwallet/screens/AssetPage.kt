package app.flickwallet.screens

import androidx.compose.ui.semantics.heading as semanticHeading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.LocalPull
import app.flickwallet.R
import app.flickwallet.core.ChainKind
import app.flickwallet.data.format.AssetDisplay
import app.flickwallet.data.format.AssetLine
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.format.forAsset
import app.flickwallet.data.model.AssetId
import androidx.compose.foundation.layout.width
import app.flickwallet.model.ActivityFilter
import app.flickwallet.model.ActivityItem
import app.flickwallet.model.ActivityItems
import app.flickwallet.model.AppFormatWords
import app.flickwallet.model.AppModel
import app.flickwallet.model.AppText
import app.flickwallet.model.AssetPages
import app.flickwallet.model.ChipPlace
import app.flickwallet.model.HistoryText
import app.flickwallet.model.SendReasons
import app.flickwallet.model.StatusChips
import app.flickwallet.model.UsdText
import app.flickwallet.model.speaksAmount
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.CoinIcon
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Icon
import app.flickwallet.ui.OptionSheet
import app.flickwallet.ui.Screen
import app.flickwallet.ui.Section
import app.flickwallet.ui.SheetOption
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

internal val ASSET_FADE = 48.dp

internal const val BAR_FILTER_MAX_SCALE = 1.75f

object AssetPageTags {
    const val CARD = "asset-page-card"
    const val HAIRLINE = "asset-page-hairline"
    const val TOTAL_ROW = "asset-page-total-row"
    const val BAR_FILTER = "asset-page-bar-filter"
}

@Composable
internal fun AssetPage(nav: Nav, model: AppModel, asset: AssetId) {
    val pull = LocalPull.current
    val page = asset.token
    val home by model.home.collectAsStateWithLifecycle()
    val activeId = model.wallet.collectAsStateWithLifecycle().value?.id
    val list = remember(page) { model.assetRows(page) }.collectAsStateWithLifecycle(remember(page) { model.lastRowsOf(page) }).value
    val view = home?.view
    val lines = view?.let { AssetPages.lines(page, it) }.orEmpty()
    val choices = lines.map { it.asset }.ifEmpty { listOf(page) }
    val display by model.display.collectAsStateWithLifecycle()
    var open by rememberSaveable(activeId, page) { mutableStateOf(false) }
    val block = AssetPages.block(page, lines, open)
    var chosenName by rememberSaveable(activeId, page) { mutableStateOf<String?>(null) }
    val chosen = chosenName?.let(AssetId::stored)?.takeIf { it in choices }
    val scope = chosen?.let { listOf(it) } ?: choices
    var expanded by rememberSaveable(activeId, page, stateSaver = ExpandedSaver) { mutableStateOf(emptySet<String>()) }
    val listItems = if (chosen == null) list.items else remember(list, chosen) {
        ActivityItems.filtered(app.flickwallet.model.TxPairs.leadWith(list.rows, chosen), list.hidden, ActivityFilter(asset = chosen), System.currentTimeMillis())
    }
    val items = remember(listItems, expanded) { ActivityItems.flatten(listItems, expanded) }
    val chipScope = choices.map { it.chain }.toSet()
    val (screenStatus, chip) = rememberScreenChip(model, chipScope)
    var statusSheet by remember { mutableStateOf(false) }
    var filterSheet by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { model.readOnScreenOpen() }
    val start = AssetPages.send(page, lines)
    val sendChip = if (start.fixed && start.asset != null) StatusChips.chip(screenStatus, null, ChipPlace.SEND, start.asset.chain)
        else StatusChips.chip(screenStatus, null, ChipPlace.SEND_PICKER)
    val reason = homeSendReason(AssetPages.sendReason(home?.sendReason), sendChip)
    val openReceive = rememberReceiveSheet(nav, model)
    val history by model.history.collectAsStateWithLifecycle()
    val running by model.historyRunning.collectAsStateWithLifecycle()
    val loading = HistoryText.of(history, running, System.currentTimeMillis())
    val online by model.online.collectAsStateWithLifecycle()
    val hasRows = if (chosen == null) !list.isEmpty else listItems.isNotEmpty()
    val bnb = bnbCoverage(model, bnbScopes(scope))
    val slot = HistoryText.slot(hasRows, HistoryText.withBnb(screenStatus?.let { s -> scope.mapNotNull { s.of(it.chain) } }, bnb))
    val bnbLine = HistoryText.line(hasRows, bnb)
    val empty = HistoryText.EMPTY
    val networkPage = AssetPages.network(page)
    val sheetTitle = if (networkPage) ActivityFilterText.ASSET else ActivityFilterText.NETWORK
    val allWord = if (networkPage) ActivityFilterText.ALL_ASSETS else ActivityFilterText.ALL_NETWORKS
    if (statusSheet) ScreenStatusSheet(model, chipScope, chip, fromSend = false, onClose = { statusSheet = false }, onServers = {
        statusSheet = false
        nav.push(Route.Endpoints)
    }, onRefresh = {
        statusSheet = false
        pull()
    })
    if (filterSheet) AssetPageSheet(page, choices, chosen, sheetTitle, allWord, { chosenName = it?.name }) { filterSheet = false }
    val filterShown = AssetCards.filterShown(choices.size, chosen != null, !list.isEmpty || page == AssetId.BNB || choices.any { it.pegged })
    val filter: (@Composable () -> Unit)? = if (!filterShown) null else { {
        val name = chosen?.let { AssetPages.name(page, it) } ?: allWord
        val said = chosen?.takeIf { it.pegged }?.let { HomeFormat.fullName(it, AppFormatWords.current) } ?: name
        NetworkFilterButton(name, "$sheetTitle: $said", chosen != null, { filterSheet = true }, Modifier.testTag(ActivityFilterTags.NETWORK_CHIP))
    } }
    val state = rememberLazyListState()
    val heading = AppText(R.string.asset_page_activities)
    val firstKey = if (items.isNotEmpty()) HEADING_KEY else items.firstOrNull { it is ActivityItem.Header }?.key ?: "filter"
    var firstIndex by remember(firstKey) { mutableIntStateOf(Int.MAX_VALUE) }
    LaunchedEffect(state, firstKey) {
        androidx.compose.runtime.snapshotFlow { state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == firstKey }?.index }
            .collect { if (it != null) firstIndex = it }
    }
    val barRoom = androidx.compose.ui.platform.LocalDensity.current.fontScale < BAR_FILTER_MAX_SCALE
    val barFilter by remember(firstKey, barRoom) { derivedStateOf { barRoom && state.firstVisibleItemIndex > firstIndex } }
    var offSnack by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(offSnack) { if (offSnack != null) { kotlinx.coroutines.delay(4_000); offSnack = null } }
    val endPad = remember { mutableIntStateOf(0) }
    val walls by model.walletList.collectAsStateWithLifecycle()
    val watched = walls.firstOrNull { it.id == activeId }?.takeIf { it.watch }
    Screen(
        pane = page.symbol, title = HomeFormat.name(page), onBack = { nav.back() }, scroll = false, gradient = true,
        actions = {
            if (filter != null && barFilter) Box(Modifier.testTag(AssetPageTags.BAR_FILTER)) { filter() }
            if (watched != null) { androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp)); WatchPill(); androidx.compose.foundation.layout.Spacer(Modifier.width(12.dp)) }
        },
    ) {
        ScreenRefreshAnnouncer(model, chipScope)
        HomeDock(
            endPad = endPad,
            sendEnabled = reason == null,
            sendReason = reason?.text,
            receiveEnabled = !SendReasons.receiveOff(reason?.reason),
            onSend = { nav.push(Route.Send(start.asset, fixed = start.fixed, token = start.token, chain = start.chain)) },
            onSendOff = { offSnack = reason?.text },
            onReceive = { openReceive(if (networkPage) listOf(page) else choices) },
            snack = offSnack,
            onSnack = { offSnack = null },
            prompt = null,
            watchOnly = watched != null,
            fadeAbove = ASSET_FADE,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            PullRefreshBox(refreshing = home?.refreshing == true, onRefresh = { pull() }, Modifier.fillMaxSize(), enabled = home != null, busyDisc = false) {
                LazyColumn(Modifier.fillMaxSize(), state = state) {
                    item(key = "head", contentType = "head") {
                        Section {
                            TotalWithChip(chip?.let { c -> { StatusChipView(c, { statusSheet = true }) } }) {
                                PageTotal(page, lines, block, display, view?.rows?.firstOrNull { it.asset == page })
                            }
                            if (watched != null && page == AssetId.BTC && app.flickwallet.model.WatchChecks.addressOnly(watched.target)) {
                                Txt(AppText(R.string.watch_this_address_only), T.body, colors.ink2)
                            }
                            SendReasons.helper(reason?.reason)?.let {
                                Gap(12.dp)
                                Txt(it, T.uiRegular, colors.ink2)
                            }
                        }
                    }
                    if (block.card || block.hairline) item(key = "assets", contentType = "assets") {
                        AssetsHeader(
                            showZero = if (block.zeros > 0) open else null,
                            onToggle = { open = !open },
                            title = if (block.label) AppText(R.string.settings_assets) else null,
                            strong = page == AssetId.BNB,
                        )
                        if (block.card) {
                            HomeCard(AssetPageTags.CARD) {
                                block.shown.forEach { line ->
                                    androidx.compose.runtime.key(line.asset) {
                                        val shows = if (AssetPages.hidden(line)) AssetDisplay(AssetDisplay.Show.TOKEN, false) else display.forAsset(line.asset)
                                        AssetRow(AssetPages.pageLine(line, unit = networkPage), shows, if (networkPage) RowFace.PAGE else RowFace.BREAKDOWN, onClick = null)
                                    }
                                }
                            }
                        } else {
                            Box(Modifier.fillMaxWidth().padding(horizontal = Shapes.homeAxis).height(1.dp).background(colors.line).testTag(AssetPageTags.HAIRLINE))
                        }
                    }
                    fun filterOnly() {
                        if (filter != null) item(key = "filter", contentType = "day") {
                            DaySlot(FIRST_DAY_SLOT, Modifier.zIndex(1f), title = {
                                Txt(heading, T.ui, colors.ink, Modifier.testTag(AssetHistoryTags.HEADING).semantics { semanticHeading() }, maxLines = 1)
                            }, action = filter)
                        }
                    }
                    if (bnbLine == HistoryText.Line.STALE) item(key = "stale", contentType = "state") {
                        StaleHistoryLine({ pull() }, online, Modifier.padding(horizontal = Shapes.homeAxis))
                    }
                    when (slot) {
                        HistoryText.Slot.LOADING -> {
                            if (filter != null) filterOnly() else item(key = "filter", contentType = "day") { Spacer(Modifier.height(FIRST_DAY_SLOT)) }
                            item(key = "state", contentType = "state") { HistoryPlaceholderCard() }
                        }
                        HistoryText.Slot.EMPTY -> item(key = "state", contentType = "state") {
                            DaySlot(FIRST_DAY_SLOT, Modifier.zIndex(1f), title = { Txt(empty, T.body, colors.ink2, Modifier.testTag(ActivityTags.STATE)) }, action = filter)
                        }
                        HistoryText.Slot.PARTIAL -> filterOnly()
                        HistoryText.Slot.UNAVAILABLE -> {
                            filterOnly()
                            item(key = "state", contentType = "state") {
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = SLOT_HEIGHT).testTag(ActivityTags.STATE).padding(horizontal = Shapes.homeAxis, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) { UnavailableLine({ pull() }, online = online) }
                            }
                        }
                        else -> if (items.isEmpty()) filterOnly()
                    }
                    assetActivityItems(items, expanded, { k -> expanded = if (k in expanded) expanded - k else expanded + k }, filter, heading, quietDates = page == AssetId.BNB) { id -> nav.push(Route.TxDetail(id)) }
                    item(key = "sheet-end", contentType = "sheet-end") {
                        Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                            if (scope.any { it.chain == ChainKind.ETH } && HistoryText.footer(hasRows, history, loading, model.historyOn)) HistoryLoading(loading, online)
                        }
                        Box(Modifier.fillMaxWidth().layout { m, c ->
                            val pad = endPad.intValue
                            val p = m.measure(androidx.compose.ui.unit.Constraints.fixed(c.maxWidth, pad))
                            layout(c.maxWidth, pad) { p.place(0, 0) }
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun TotalWithChip(chip: (@Composable () -> Unit)?, total: @Composable () -> Unit) {
    if (chip == null) { total(); return }
    androidx.compose.ui.layout.Layout(contents = listOf(total, chip), modifier = Modifier.fillMaxWidth().testTag(AssetPageTags.TOTAL_ROW)) { (ts, cs), c ->
        val loose = c.copy(minWidth = 0, minHeight = 0)
        val gap = 12.dp.roundToPx()
        val ch = cs.first().measure(loose)
        val t = ts.first().measure(loose)
        val fits = t.width + gap + ch.width <= c.maxWidth
        val h = if (fits) maxOf(t.height, ch.height) else t.height + ch.height
        layout(c.maxWidth, h) {
            t.place(0, 0)
            if (fits) ch.place(c.maxWidth - ch.width, (t.height - ch.height) / 2) else ch.place(c.maxWidth - ch.width, t.height)
        }
    }
}

@Composable
private fun PageTotal(page: AssetId, lines: List<AssetLine>, block: AssetPages.Block, display: Map<AssetId, AssetDisplay>, total: AssetLine?) {
    val usd = AssetPages.usdTotal(page, lines, lines.firstOrNull()?.priced == true, UsdText.symbol)
    if (usd != null) {
        AssetBalance(AssetDisplay.Value(usd, null, mainMuted = block.dim))
        return
    }
    if (total != null) {
        val value = display.forAsset(total.asset).detail(total, UsdText.symbol)
        AssetBalance(if (page.pegged) value.copy(sub = listOfNotNull(value.sub, ChainKind.BNB_NAME).joinToString(" · ")) else value)
        if (!block.card && !block.hairline) {
            val pending = total.inFlightUnits.removePrefix(", ")
            if (pending.isNotEmpty()) Txt(pending, T.body, colors.warn, Modifier.speaksAmount(pending))
        }
    }
}

@Composable
private fun AssetPageSheet(page: AssetId, choices: List<AssetId>, chosen: AssetId?, title: String, all: String, onPick: (AssetId?) -> Unit, onClose: () -> Unit) {
    OptionSheet(title, onClose = onClose) { close ->
        SheetOption(
            selected = chosen == null,
            onClick = { onPick(null); close() },
            said = all,
            lead = { Box(Modifier.size(32.dp).clip(CircleShape).background(colors.mutedBg), contentAlignment = Alignment.Center) { Icon(StackIcon, colors.ink, 18.dp) } },
        ) { Txt(all, T.body, colors.ink) }
        choices.forEach { a ->
            SheetOption(
                selected = chosen == a,
                onClick = { onPick(a); close() },
                said = HomeFormat.fullName(a, AppFormatWords.current),
                lead = { CoinIcon(HomeFormat.coin(a), size = 32.dp) },
            ) { Txt(AssetPages.name(page, a), T.body, colors.ink, maxLines = 1) }
        }
    }
}
