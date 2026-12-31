package app.flickwallet.screens

import app.flickwallet.model.AppFormatWords
import app.flickwallet.R
import app.flickwallet.model.AppText
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import app.flickwallet.ui.AddressFace
import app.flickwallet.ui.AddressForm
import app.flickwallet.ui.Card
import app.flickwallet.ui.Dir
import app.flickwallet.ui.CoinIcon
import app.flickwallet.ui.Icon
import app.flickwallet.ui.OptionSheet
import app.flickwallet.ui.SheetOption
import app.flickwallet.ui.LocalCoinRing
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import app.flickwallet.model.ActivityFilter
import app.flickwallet.model.UsdText
import app.flickwallet.model.ActivityFilters
import app.flickwallet.model.AddressKind
import app.flickwallet.model.SendPick
import app.flickwallet.data.format.forAsset
import app.flickwallet.ui.RoundAction
import app.flickwallet.ui.RowDivider
import app.flickwallet.ui.DateHeader
import app.flickwallet.ui.TxRow
import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.zIndex
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.testTag
import app.flickwallet.ui.LoadingArc
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.format.Explorer
import app.flickwallet.data.format.Money
import app.flickwallet.model.SendWords
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.fee.feePrices
import app.flickwallet.model.AppModel
import app.flickwallet.model.BtcConfs
import app.flickwallet.model.RowUi
import app.flickwallet.model.TransactionStatusText
import app.flickwallet.model.SendText
import app.flickwallet.model.HistoryText
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.AddressBlock
import app.flickwallet.ui.ButtonPair
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.model.SpeedUpText
import app.flickwallet.ui.Divider
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Heading
import app.flickwallet.ui.Icons
import app.flickwallet.ui.LabelValue
import app.flickwallet.ui.Screen
import app.flickwallet.ui.Section
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.model.speaksAmount
import app.flickwallet.model.spokenAmount

import app.flickwallet.Clipboard
import app.flickwallet.LocalPull
import app.flickwallet.core.ChainKind
import app.flickwallet.core.Network
import app.flickwallet.data.btc.BtcLedger
import app.flickwallet.data.format.AssetDisplay
import app.flickwallet.data.format.Explorers
import app.flickwallet.data.format.Unsent
import app.flickwallet.data.format.VisibleRows
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletRules
import app.flickwallet.fee.FeeAsset
import app.flickwallet.fee.FeeModel
import app.flickwallet.fee.FeeRow
import app.flickwallet.fee.TxFee
import app.flickwallet.model.ActivityItem
import app.flickwallet.model.ActivityItems
import app.flickwallet.model.ChipPlace
import app.flickwallet.model.DetailRows
import app.flickwallet.model.OutWords
import app.flickwallet.model.SendReasons
import app.flickwallet.model.StatusChips
import app.flickwallet.model.TxDetailText
import app.flickwallet.model.UnsentText
import app.flickwallet.nav.RowOrigins
import app.flickwallet.ui.LabelBar
import app.flickwallet.ui.NavBarSpace
import app.flickwallet.ui.OwnWalletPill
import app.flickwallet.ui.RowIconButton
import app.flickwallet.ui.Snack
private val COPIED: String get() = AppText(R.string.receive_copied)

object Tight {
    private const val SCALE = 2f

    @Composable
    fun on(): Boolean = androidx.compose.ui.platform.LocalConfiguration.current.fontScale >= SCALE

    @Composable
    fun gap(normal: androidx.compose.ui.unit.Dp): androidx.compose.ui.unit.Dp =
        if (on() && normal > 8.dp) 8.dp else normal

    @Composable
    fun coin(): androidx.compose.ui.unit.Dp = if (on()) 40.dp else 56.dp
}

@Composable
fun CopyIconButton(label: String, clipLabel: String, value: String, activity: Activity, modifier: Modifier = Modifier) {
    var copied by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.LaunchedEffect(copied) {
        if (copied) {
            if (android.os.Build.VERSION.SDK_INT <= 32) view.announceForAccessibility(COPIED)
            kotlinx.coroutines.delay(2_000)
            copied = false
        }
    }
    RowIconButton(
        if (copied) Icons.Check else Icons.Copy, label,
        {
            Clipboard.copyPublic(activity, clipLabel, value)
            copied = true
        },
        modifier, tint = if (copied) colors.ink else colors.ink2, state = if (copied) COPIED else null,
    )
}

@Composable
fun ExplorerIconButton(model: AppModel, nav: Nav, activity: Activity, hash: String, onLinkCopied: () -> Unit, modifier: Modifier = Modifier, chain: ChainKind = ChainKind.ETH) {
    val explorer = Explorers.of(chain)
    val url = explorer.txUrl(model.coreNetwork, hash) ?: return
    val open: () -> Unit = {
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, url.toUri())
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            activity.startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            Clipboard.copyPublic(activity, explorer.clipLabel, url)
            onLinkCopied()
        }
    }
    RowIconButton(
        Icons.External, AppText(R.string.explorer_button, explorer.site(model.coreNetwork)),
        { if (nav.idle) open() },
        modifier,
    )
}

@Composable
fun AddressFieldBlock(
    label: String,
    address: String,
    ownName: String?,
    activity: Activity?,
    highlight: Set<Int> = emptySet(),
    selectable: Boolean = false,
    oneNode: Boolean = true,
    bright: Boolean = false,
    spokenLabel: String = label,
) {
    val says = "$spokenLabel, " + (if (ownName != null) AppText(R.string.detail_your_wallet, ownName) + ", " else "") +
        address.toCharArray().joinToString(" ")
    val lineHeight = with(androidx.compose.ui.platform.LocalDensity.current) { T.titleRegular.lineHeight.toDp() }
    Box(Modifier.fillMaxWidth().padding(start = Shapes.gutter, end = Shapes.rail)) {
        Column(if (oneNode) Modifier.clearAndSetSemantics { contentDescription = says } else Modifier) {
            LabelBar(
                minHeight = if (ownName != null) 48.dp else 0.dp,
                trailing = ownName?.let { { OwnWalletPill(it) } },
            ) { Txt(label, T.meta, colors.ink2, if (spokenLabel != label) Modifier.semantics { contentDescription = spokenLabel } else Modifier) }
            Gap(8.dp)
            AddressBlock(address, highlight = highlight, selectable = selectable, bright = bright)
        }
        if (activity != null) {
            CopyIconButton(
                AppText(R.string.receive_copy_address), AppText(R.string.send_address_eth), address, activity,
                Modifier.align(Alignment.BottomEnd).offset(x = Shapes.iconHang, y = 24.dp - lineHeight / 2),
            )
        }
    }
}

@Composable
fun TransactionIdBlock(model: AppModel, nav: Nav, activity: Activity, hash: String, explorer: Boolean) {
    var linkCopied by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(linkCopied) {
        if (linkCopied > 0) {
            kotlinx.coroutines.delay(4_000)
            linkCopied = 0
        }
    }
    Box(Modifier.fillMaxWidth().padding(start = Shapes.gutter, end = Shapes.rail)) {
        Column(
            Modifier.clearAndSetSemantics {
                contentDescription = AppText(R.string.detail_tx_spoken, hash.take(6), hash.takeLast(4))
            },
        ) {
            LabelBar(
                Modifier.padding(end = 48.dp * 2 + 8.dp - Shapes.iconHang),
            ) { Txt(AppText(R.string.detail_tx_label), T.meta, colors.ink2) }
            Txt("${hash.take(6)}…${hash.takeLast(4)}", T.body)
        }
        Row(
            Modifier.align(Alignment.TopEnd).offset(x = Shapes.iconHang),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CopyIconButton(AppText(R.string.detail_copy_tx), AppText(R.string.detail_tx_label), hash, activity)
            if (explorer) ExplorerIconButton(model, nav, activity, hash, { linkCopied++ })
        }
    }
    app.flickwallet.ui.SnackSlot(if (linkCopied > 0) Unit else null) {
        Column {
            Gap(8.dp)
            Section { Snack(AppText(R.string.update_link_copied)) }
        }
    }
}

@Composable
private fun RowUi.Tone.color(): Color = when (this) {
    RowUi.Tone.NORMAL -> colors.ink2
    RowUi.Tone.WARN -> colors.warn
    RowUi.Tone.DANGER -> colors.danger
}

@Composable
fun ActivityRow(r: RowUi, form: AddressForm, onClick: () -> Unit) {
    val verbColor = when (r.tone) {
        RowUi.Tone.NORMAL -> colors.ink
        else -> r.tone.color()
    }
    val coords = androidx.compose.runtime.remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    androidx.compose.foundation.layout.Box(Modifier.onGloballyPositioned { coords[0] = it }) {
        TxRow(
            symbol = r.symbol, dir = r.dir, verb = r.verb, who = r.whoIn(form), whoSaid = r.whoSaid, amount = r.amount, received = r.received, time = r.time,
            status = r.status, statusColor = r.tone.color(), verbColor = verbColor, struck = r.struck, ownName = r.ownName, usd = r.usd, spam = r.spam,
            onClick = {
                android.os.Trace.beginAsyncSection("tap:detail", 0)
                coords[0]?.takeIf { it.isAttached }?.let { RowOrigins.put(r.id, it.boundsInRoot().center.y) }
                onClick()
            },
        )
    }
}

fun LazyListScope.activityItems(
    items: List<ActivityItem>, expanded: Set<String>, onToggle: (String) -> Unit, form: AddressForm, onRow: (Long) -> Unit,
) {
    var prevRow = false
    for (it in items) {
        when (it) {
            is ActivityItem.Header -> {
                item(key = it.key, contentType = "group") { Box(Modifier.background(colors.sunk)) { DateHeader(RowUi.groupLabel(it.label), it.said) } }
                prevRow = false
            }
            is ActivityItem.Tx -> {
                val divider = prevRow
                item(key = it.row.id, contentType = "tx") {
                    Column(Modifier.background(colors.sunk)) {
                        if (divider) RowDivider()
                        ActivityRow(it.row, form) { onRow(it.row.id) }
                    }
                }
                prevRow = true
            }
            is ActivityItem.HiddenLine -> {
                val divider = prevRow
                item(key = it.key, contentType = "hidden") {
                    Column(Modifier.background(colors.sunk)) {
                        if (divider) RowDivider()
                        HiddenLine(it.count, it.key in expanded) { onToggle(it.key) }
                    }
                }
                prevRow = true
            }
        }
    }
}

fun LazyListScope.activityItems(rows: List<RowUi>, form: AddressForm, onRow: (Long) -> Unit) {
    rows.forEachIndexed { i, r ->
        val first = i == 0 || rows[i - 1].group != r.group
        if (first) item(key = "g:${r.group}:${r.id}", contentType = "group") { Box(Modifier.background(colors.sunk)) { DateHeader(RowUi.groupLabel(r.group)) } }
        item(key = r.id, contentType = "tx") {
            Column(Modifier.background(colors.sunk)) {
                if (!first) RowDivider()
                ActivityRow(r, form) { onRow(r.id) }
            }
        }
    }
}

@Composable
fun addressForm(rows: List<RowUi>, column: androidx.compose.ui.unit.Dp, memo: AddressFormMemo): AddressForm {
    val density = androidx.compose.ui.platform.LocalDensity.current
    if (density.fontScale >= 1.5f) return AddressForm.FULL
    val resolver = androidx.compose.ui.platform.LocalFontFamilyResolver.current
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val columnPx = with(density) { column.roundToPx() }
    val gap = with(density) { 12.dp.roundToPx() }
    val pairs = androidx.compose.runtime.remember(rows) { rows.mapNotNullTo(LinkedHashSet()) { r -> r.address?.let { it to r.usd } }.toList() }
    val key = Triple(columnPx, density.fontScale, density.density)
    val initial = memo.last?.takeIf { it.first == key }?.second ?: if (density.fontScale >= 1.3f) AddressForm.TIGHT else AddressForm.FULL
    val answer by androidx.compose.runtime.produceState(initial, pairs, key) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val measurer = androidx.compose.ui.text.TextMeasurer(resolver, density, layoutDirection, cacheSize = 0)
            val widths = HashMap<String, Int>()
            AddressForm.pick(pairs, columnPx, gap) { s -> widths.getOrPut(s) { measurer.measure(AddressFace.annotate(s), T.meta, maxLines = 1, softWrap = false).size.width } }
        }
        memo.last = key to value
    }
    return answer
}

class AddressFormMemo {
    @Volatile var last: Pair<Triple<Int, Float, Float>, AddressForm>? = null
}

class UiMemos {
    val home = AddressFormMemo()

    val asset = AddressFormMemo()

    @Volatile var threeLines: Pair<Triple<Int, Float, Float>, Boolean>? = null
}

@Composable
fun uiMemos(): UiMemos {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    return (context as? app.flickwallet.FlickApp)?.uiMemos ?: androidx.compose.runtime.remember { UiMemos() }
}

const val ASSET_MAIN = "asset-main"

const val ASSET_SUB = "asset-sub"

internal object AssetMainFit {
    const val MAX_SP = 40
    const val MIN_SP = 20

    data class Fit(val sp: Int, val wrap: Boolean)

    fun pick(fits: (Int) -> Boolean): Fit =
        (MAX_SP downTo MIN_SP).firstOrNull(fits)?.let { Fit(it, false) } ?: Fit(MIN_SP, true)
}

@Composable
internal fun AssetBalance(v: AssetDisplay.Value) {
    val mainSpoken = when {
        v.unread -> spokenValue(v)
        v.mainMuted -> AppText(R.string.value_usd_pending)
        else -> spokenAmount(v.main)
    }
    Column {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            val measurer = androidx.compose.ui.text.rememberTextMeasurer()
            val base = T.big.copy(color = if (v.mainMuted) colors.ink2 else colors.ink)
            val width = constraints.maxWidth
            val fit = androidx.compose.runtime.remember(v.main, width, measurer, base) {
                AssetMainFit.pick { sp ->
                    measurer.measure(v.main, base.copy(fontSize = sp.sp), maxLines = 1, softWrap = false).size.width <= width
                }
            }
            val style = if (fit.wrap) base.copy(fontSize = fit.sp.sp, lineHeight = (fit.sp * 1.15f).sp) else base.copy(fontSize = fit.sp.sp)
            androidx.compose.foundation.text.BasicText(
                if (fit.wrap) Money.wrappable(v.main) else v.main,
                Modifier.testTag(ASSET_MAIN).semantics { contentDescription = mainSpoken },
                style = style,
                maxLines = if (fit.wrap) Int.MAX_VALUE else 1,
                softWrap = fit.wrap,
            )
        }
        v.sub?.let { sub ->
            val subSpoken = if (v.subMuted) AppText(R.string.value_usd_pending) else spokenAmount(sub)
            Txt(sub, T.body, colors.ink2, Modifier.testTag(ASSET_SUB).semantics { contentDescription = subSpoken }, speak = false)
        }
    }
}

@Composable
private fun ActivityList(nav: Nav, model: AppModel, asset: AssetId?) {
    val pull = LocalPull.current
    val asTab = asset == null
    val token = asset?.token
    val home by model.home.collectAsStateWithLifecycle()
    val activeId = model.wallet.collectAsStateWithLifecycle().value?.id
    val list = if (token == null) {
        val all by model.activityAll.collectAsStateWithLifecycle()
        val active by model.wallet.collectAsStateWithLifecycle()
        all?.takeIf { it.first == active?.id }?.second ?: androidx.compose.runtime.remember(active?.id) { model.lastRowsOf(null) }
    } else {
        androidx.compose.runtime.remember(token) { model.assetRows(token) }.collectAsStateWithLifecycle(androidx.compose.runtime.remember(token) { model.lastRowsOf(token) }).value
    }
    val line = token?.let { t -> home?.view?.rows?.firstOrNull { it.asset == t } }
    val networks = line?.parts?.map { it.asset } ?: listOfNotNull(token)
    var networkName by androidx.compose.runtime.saveable.rememberSaveable(activeId, token) { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val network = networkName?.let(AssetId::stored)?.takeIf { it in networks }
    val scope = network?.let { listOf(it) } ?: networks
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(activeId, token, stateSaver = ExpandedSaver) {
        androidx.compose.runtime.mutableStateOf(emptySet<String>())
    }
    val listItems = if (network == null) list.items else androidx.compose.runtime.remember(list, network) {
        ActivityItems.filtered(list.rows, list.hidden, ActivityFilter(asset = network), System.currentTimeMillis())
    }
    val items = androidx.compose.runtime.remember(listItems, expanded) { ActivityItems.flatten(listItems, expanded) }
    val form = addressForm(
        androidx.compose.runtime.remember(items) { items.mapNotNull { (it as? ActivityItem.Tx)?.row } },
        assetAddressColumn(windowWidthDp()), uiMemos().asset,
    )
    val display by model.display.collectAsStateWithLifecycle()
    val chipScope = token?.let { networks.map { it.chain }.toSet() }
    val (screenStatus, chip) = rememberScreenChip(model, chipScope)
    var statusSheet by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var networkSheet by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) { model.readOnScreenOpen() }
    val sendFixed = line?.parts?.let { parts -> (parts.filter { it.spendable.signum() > 0 }.singleOrNull() ?: parts.singleOrNull())?.asset } ?: token?.takeIf { !it.shared }
    val sendChip = token?.let {
        if (sendFixed != null) StatusChips.chip(screenStatus, null, ChipPlace.SEND, sendFixed.chain) else StatusChips.chip(screenStatus, null, ChipPlace.SEND_PICKER)
    }
    val reason = homeSendReason(home?.sendReason, sendChip)
    val openReceive = rememberReceiveSheet(nav, model)
    val history by model.history.collectAsStateWithLifecycle()
    val running by model.historyRunning.collectAsStateWithLifecycle()
    val loading = HistoryText.of(history, running, System.currentTimeMillis())
    val online by model.online.collectAsStateWithLifecycle()
    val hasRows = if (network == null) !list.isEmpty else listItems.isNotEmpty()
    val slot = HistoryText.slot(hasRows, if (token == null) screenStatus?.chains else screenStatus?.let { s -> scope.mapNotNull { s.of(it.chain) } })
    val empty = if (token != null && network != null) SendPick.noneOn(token, AddressKind.of(network.chain)) else HistoryText.EMPTY
    val title = token?.let(HomeFormat::name) ?: AppText(R.string.activity_title)
    if (statusSheet) ScreenStatusSheet(model, chipScope, chip, fromSend = false, onClose = { statusSheet = false }, onServers = {
        statusSheet = false
        nav.push(Route.Endpoints)
    }, onRefresh = {
        statusSheet = false
        pull()
    })
    if (networkSheet) NetworkSheet(networks, network, { networkName = it?.name }) { networkSheet = false }
    Screen(
        pane = token?.symbol ?: AppText(R.string.activity_title), title = title, onBack = { nav.back() }, scroll = false, gradient = true, listFade = true,
        chip = chip?.let { c -> { StatusChipView(c, { statusSheet = true }) } },
    ) {
        ScreenRefreshAnnouncer(model, chipScope)
        val filter: (@androidx.compose.runtime.Composable () -> Unit)? =
            if (token == null || !AssetCards.filterShown(networks.size, network != null, !list.isEmpty)) null
            else { {
                val name = network?.let { ActivityFilters.network(it) } ?: ActivityFilterText.ALL_NETWORKS
                NetworkFilterButton(name, "${ActivityFilterText.NETWORK}: $name", network != null, { networkSheet = true }, Modifier.testTag(ActivityFilterTags.NETWORK_CHIP))
            } }
        PullRefreshBox(refreshing = home?.refreshing == true, onRefresh = { pull() }, Modifier.fillMaxSize(), enabled = home != null, busyDisc = false) {
        LazyColumn(Modifier.fillMaxSize(), state = if (asTab) model.activityList else androidx.compose.foundation.lazy.rememberLazyListState()) {
            if (token != null) item(key = "head", contentType = "head") {
                Section {
                    if (line != null) {
                        AssetBalance(display.forAsset(line.asset).detail(line, UsdText.symbol))
                        val pending = line.inFlightUnits.removePrefix(", ")
                        if (pending.isNotEmpty()) Txt(pending, T.body, colors.warn, Modifier.speaksAmount(pending))
                    }
                    SendReasons.helper(reason?.reason)?.let {
                        Gap(12.dp)
                        Txt(it, T.uiRegular, colors.ink2)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(40.dp, Alignment.CenterHorizontally)) {
                    RoundAction(AppText(R.string.send_title), Icons.ArrowUpRight, {
                        nav.push(if (sendFixed != null) Route.Send(sendFixed, fixed = true) else Route.Send(token = token))
                    }, primary = true, enabled = reason == null, disabledReason = reason?.text, iconSize = 12.dp)
                    RoundAction(AppText(R.string.receive), Icons.ArrowDownLeft, { openReceive(networks) }, iconSize = 12.dp,
                        enabled = !SendReasons.receiveOff(reason?.reason), disabledReason = reason?.takeIf { SendReasons.receiveOff(it.reason) }?.text)
                }
                if (line != null && line.networks.isNotEmpty()) {
                    Gap(8.dp)
                    androidx.compose.runtime.CompositionLocalProvider(LocalCoinRing provides colors.page) {
                        line.networks.forEach { part ->
                            AssetRow(part, display.forAsset(part.asset), RowFace.NETWORK, onClick = null)
                        }
                    }
                    Gap(8.dp)
                }
            }
            item(key = "history-gap", contentType = "history-gap") { Spacer(Modifier.height(8.dp)) }
            fun filterOnly() {
                if (filter != null) item(key = "filter", contentType = "day") { DaySlot(FIRST_DAY_SLOT, Modifier.zIndex(1f), title = {}, action = filter) }
            }
            when (slot) {
                HistoryText.Slot.LOADING -> {
                    if (filter != null) filterOnly() else item(key = "filter", contentType = "day") { Spacer(Modifier.height(FIRST_DAY_SLOT)) }
                    item(key = "state", contentType = "state") { HistoryPlaceholderCard() }
                }
                HistoryText.Slot.EMPTY -> item(key = "state", contentType = "state") {
                    DaySlot(FIRST_DAY_SLOT, Modifier.zIndex(1f), title = { Txt(empty, T.body, colors.ink2, Modifier.testTag(ActivityTags.STATE)) }, action = filter)
                }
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
            assetActivityItems(items, expanded, { k -> expanded = if (k in expanded) expanded - k else expanded + k }, form, filter) { id -> nav.push(Route.TxDetail(id)) }
            item(key = "sheet-end", contentType = "sheet-end") {
                Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 24.dp)) {
                    if ((token == null || scope.any { it.chain == ChainKind.ETH }) && HistoryText.footer(hasRows, history, loading, model.historyOn)) HistoryLoading(loading, online)
                }
                NavBarSpace()
            }
        }
        }
    }
}

@Composable
private fun NetworkSheet(networks: List<AssetId>, chosen: AssetId?, onPick: (AssetId?) -> Unit, onClose: () -> Unit) {
    OptionSheet(ActivityFilterText.NETWORK, onClose = onClose) { close ->
        SheetOption(
            selected = chosen == null,
            onClick = { onPick(null); close() },
            said = ActivityFilterText.ALL_NETWORKS,
            lead = { Box(Modifier.size(32.dp).clip(CircleShape).background(colors.mutedBg), contentAlignment = Alignment.Center) { Icon(StackIcon, colors.ink, 18.dp) } },
        ) { Txt(ActivityFilterText.ALL_NETWORKS, T.body, colors.ink) }
        networks.forEach { a ->
            SheetOption(
                selected = chosen == a,
                onClick = { onPick(a); close() },
                said = HomeFormat.fullName(a, AppFormatWords.current),
                lead = { CoinIcon(HomeFormat.coin(a), size = 32.dp, ring = colors.raised) },
            ) { Txt(ActivityFilters.network(a), T.body, colors.ink, maxLines = 1) }
        }
    }
}

@Composable
fun AssetScreen(nav: Nav, model: AppModel, asset: AssetId) = ActivityList(nav, model, asset)


@Composable
fun TxDetailScreen(nav: Nav, model: AppModel, activity: Activity, id: Long) {
    androidx.compose.runtime.LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos { }
        android.os.Trace.endAsyncSection("tap:detail", 0)
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var sendNowError by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val view by model.activityRows.collectAsStateWithLifecycle()
    val all = view.rows
    val wallets by model.walletList.collectAsStateWithLifecycle()
    val activeId = model.wallet.collectAsStateWithLifecycle().value?.id
    val chains by androidx.compose.runtime.remember(activeId) { model.chainInputsOf(activeId ?: 0) }.collectAsStateWithLifecycle(emptyList())
    val stored by androidx.compose.runtime.remember(id) { model.transaction(id) }.collectAsStateWithLifecycle(null)
    (chains.firstNotNullOfOrNull { c -> c.row(id)?.let { c.chain to it } } ?: stored?.takeIf { it.asset.chain != ChainKind.ETH }?.let { it.asset.chain to it })?.let { (chain, t) ->
        ChainRowDetail(nav, model, activity, chain, t, wallets)
        return
    }
    val t = all.firstOrNull { it.id == id } ?: view.hidden.firstOrNull { it.row.id == id }?.row ?: stored?.takeIf { it.asset.chain == ChainKind.ETH } ?: return
    val now = androidx.compose.runtime.remember(t.status, t.updatedAt) { System.currentTimeMillis() }
    val headNow by model.head.collectAsStateWithLifecycle()
    val confirmedText = TransactionStatusText.confirmed(t, headNow, now)
    val out = t.direction == Direction.OUT
    val checked by model.checkedMs.collectAsStateWithLifecycle()
    val info = androidx.compose.runtime.remember(all, checked) { VisibleRows.info(all, checked) }[t.id]
    val spedUpAt = info?.spedUpAtMs
    val earliest = info?.earliestMs ?: t.createdAt
    val stuck = info?.stuck == true && t.logIndex == -1L && t.nonce != null
    val behind = info?.behind == true
    val rejectedSpeedUp = VisibleRows.isRejectedSpeedUp(t, all)
    val unsent = androidx.compose.runtime.remember(t, view) {
        Unsent.of(t, view.withPeers)?.let {
            UnsentText.of(t, it, sendAgainAllowed = !rejectedSpeedUp && !SendText.isMismatch(t.error))
        }
    }
    val title = when {
        unsent != null -> unsent.title
        t.status == TxStatus.UNSEEN -> AppText(R.string.row_retrying)
        t.status == TxStatus.REJECTED || t.status == TxStatus.REPLACED || t.status == TxStatus.DROPPED || t.status == TxStatus.EXPIRED -> AppText(R.string.row_not_sent)
        t.status == TxStatus.FAILED -> AppText(R.string.row_failed)
        t.status == TxStatus.SUPERSEDED -> AppText(R.string.detail_replaced)
        out -> OutWords.title(t)
        else -> OutWords.RECEIVED
    }
    val realHash = t.hash.startsWith("0x")
    val ownSend = out && t.logIndex == -1L
    val sentByWallet by androidx.compose.runtime.produceState(false, t.id, t.status, t.updatedAt) {
        value = out && runCatching { model.repo.sentByThisWallet(t.id) }.getOrDefault(false)
    }
    val struck = t.status == TxStatus.REJECTED || t.status == TxStatus.FAILED || t.status == TxStatus.SUPERSEDED ||
        t.status == TxStatus.REPLACED || t.status == TxStatus.DROPPED || t.status == TxStatus.EXPIRED
    val status = if (unsent != null) {
        unsent.explanation to DetailTone.INK2
    } else if (t.status == TxStatus.PENDING && stuck) {
        (if (spedUpAt != null) SpeedUpText.stuckRepeatStatus(HomeFormat.time(spedUpAt, now, words = AppFormatWords.current)) else SpeedUpText.stuckStatus(HomeFormat.time(earliest, now, words = AppFormatWords.current))) to DetailTone.WARN
    } else if (t.status == TxStatus.PENDING && behind) {
        SpeedUpText.BEHIND_STATUS to DetailTone.WARN
    } else when (t.status) {
        TxStatus.SIGNED, TxStatus.PENDING -> AppText(R.string.detail_waiting) to DetailTone.WARN
        TxStatus.UNSEEN -> SendText.STILL_SENDING to DetailTone.WARN
        TxStatus.CONFIRMED -> confirmedText.detail to DetailTone.INK2
        TxStatus.FINAL -> TransactionStatusText.FINAL to DetailTone.INK2
        TxStatus.REJECTED -> if (SendText.isMismatch(t.error)) AppText(R.string.unsent_mismatch) to DetailTone.DANGER else AppText(R.string.detail_rejected_reason, SendWords.rejectShort(t.error)) to DetailTone.INK2
        TxStatus.FAILED -> AppText(if (t.error == "reverted") R.string.detail_failed_reverted else R.string.detail_failed_gas) to DetailTone.DANGER
        TxStatus.SUPERSEDED -> AppText(R.string.detail_replaced_newer) to DetailTone.INK2
        TxStatus.REPLACED -> AppText(R.string.detail_replaced_other) to DetailTone.INK2
        TxStatus.DROPPED -> AppText(R.string.detail_dropped) to DetailTone.INK2
        TxStatus.EXPIRED -> AppText(R.string.detail_expired_balance) to DetailTone.INK2
    }
    val speedUp = ownSend && stuck && t.status == TxStatus.PENDING
    val sendAgain = unsent == null && ownSend && !rejectedSpeedUp && !SendText.isMismatch(t.error) &&
        (t.status == TxStatus.REJECTED || t.status == TxStatus.UNSEEN || t.status == TxStatus.FAILED || t.status == TxStatus.DROPPED)
    val unsentActions = if (ownSend) unsent?.detailActions.orEmpty() else emptyList()
    val sendNow = sendAgain && t.status == TxStatus.UNSEEN && unsentActions.isEmpty()
    val txStatus = rememberSendStatus(model, t.asset.chain, shown = speedUp || sendNow)
    val unavailable = txStatus.unavailable
    val again = again@{
        if (!nav.idle) return@again
        model.send = null
        nav.replaceTop(Route.Send(t.asset, t.counterparty, Money.input(t.amount, t.asset)))
    }
    val act = { a: UnsentText.Action ->
        {
            when (a) {
                UnsentText.Action.SEND_AGAIN -> again()
                else -> unsent?.link?.let { l -> if (nav.idle) nav.push(Route.TxDetail(l.id)) }
            }
            Unit
        }
    }
    val dir = when {
        !out -> Dir.IN
        t.status == TxStatus.SIGNED || t.status == TxStatus.PENDING || t.status == TxStatus.UNSEEN -> Dir.PENDING
        unsent != null -> unsent.dir
        struck -> Dir.FAILED
        else -> Dir.OUT
    }
    val spedUp = listOfNotNull(
        DetailRows.spedUp(spedUpAt, t.status) { HomeFormat.timeAlone(it, now, words = AppFormatWords.current) },
        DetailRows.Row(SpeedUpText.SPEED_UP_LABEL, SpeedUpText.NOT_NEEDED).takeIf { info?.speedUpNotNeeded == true },
    )
    val body = DetailBody(
        title = title,
        coin = HomeFormat.coin(t.asset),
        dir = dir,
        amount = if (unsent != null) detailAmount(t) else signedAmount(out, t),
        unit = t.asset.symbol,
        amountTone = if (unsent != null || struck) DetailTone.INK2 else if (out) DetailTone.INK else DetailTone.GREEN,
        strike = unsent == null && struck,
        said = unsent?.spokenAmount(spokenAmount(detailAmount(t) + " " + t.asset.symbol)),
        status = status.first,
        statusTone = status.second,
        who = t.counterparty?.let { DetailWho.Address(AppText(if (out) R.string.detail_to else R.string.detail_from), it, copy = ownSend || sentByWallet) },
        chain = ChainKind.ETH,
        explorer = Explorer.shows(t.status, t.hash),
        rows = DetailRows.rows(
            DetailRows.network(t.asset.chain, model.coreNetwork),
            TxDetailText.date(t, info?.earliestMs),
            spedUp,
            DetailRows.confirmations(t.status, t.block, headNow),
        ),
        hash = realHash,
    )
    ChainTxDetail(
        nav, model, activity, t, body, wallets,
        status = txStatus,
        tight = true,
        liveStatus = true,
        statusExtra = {
            if (stuck && t.status == TxStatus.PENDING) {
                Gap(8.dp)
                Txt(SpeedUpText.SPEED_UP_LINE, T.body)
            }
        },
        afterStatus = {
            if (t.status == TxStatus.UNSEEN && out && spedUpAt == null) {
                Gap(8.dp)
                Txt(AppText(R.string.detail_next_replaces), T.body)
            }
            sendNowError?.let {
                Gap(8.dp)
                Txt(it, T.body, colors.danger)
            }
        },
        bottom = if (unsentActions.isNotEmpty()) {
            {
                if (unsentActions.size == 1) {
                    PrimaryButton(unsentActions[0].label, act(unsentActions[0]), Modifier.fillMaxWidth())
                } else {
                    ButtonPair(unsentActions[0].label, act(unsentActions[0]), unsentActions[1].label, act(unsentActions[1]))
                }
            }
        } else if (!speedUp && !sendAgain) null else {
            {
            if (speedUp) {
                PrimaryButton(SpeedUpText.SPEED_UP, {
                    if (nav.idle) {
                        model.startSpeedUp(t)
                        nav.push(Route.Review)
                    }
                }, Modifier.fillMaxWidth(), enabled = unavailable == null, unavailable = unavailable, onUnavailable = txStatus.blocked)
                if (sendAgain) Gap(12.dp)
            }
            if (sendAgain) {
                if (t.status == TxStatus.UNSEEN && spedUpAt != null) {
                    PrimaryButton(AppText(R.string.detail_send_now), { if (nav.idle) scope.launch { sendNowError = model.sendNow(t) } }, Modifier.fillMaxWidth(), enabled = unavailable == null, unavailable = unavailable, onUnavailable = txStatus.blocked)
                } else if (t.status == TxStatus.UNSEEN) {
                    ButtonPair(
                        AppText(R.string.detail_send_again), again, AppText(R.string.detail_send_now), { if (nav.idle) scope.launch { sendNowError = model.sendNow(t) } },
                        rightEnabled = unavailable == null, rightUnavailable = unavailable, onRightUnavailable = txStatus.blocked,
                    )
                } else {
                    PrimaryButton(AppText(R.string.detail_send_again), again, Modifier.fillMaxWidth())
                }
            }
            }
        },
    )
}

@Composable
private fun BigAmount(number: String, unit: String, color: Color, strike: Boolean = false, usd: String? = null, said: String? = null, sats: String? = null) {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        val max = constraints.maxWidth
        val style = androidx.compose.runtime.remember(number, max, density) {
            var st = T.big
            while (st.fontSize.value > 24f && measurer.measure(number, st, maxLines = 1, softWrap = false).size.width > max) {
                st = st.copy(fontSize = (st.fontSize.value - 2f).sp, lineHeight = (st.fontSize.value - 2f).sp * 1.15f)
            }
            st
        }
        val m = Modifier.semantics { contentDescription = said ?: spokenAmount("$number $unit") }
        app.flickwallet.ui.AmountTxt("$number $unit", style, color, m, sign = app.flickwallet.ui.SignedAmount.DETAIL, strike = strike)
    }
    if (usd != null || sats != null) {
        val line = listOfNotNull(sats, usd).joinToString(" \u00B7 ")
        val spoken = listOfNotNull(sats, usd?.let(::spokenAmount)).joinToString(", ")
        Gap(2.dp)
        Txt(line, T.body, colors.ink2, Modifier.semantics { contentDescription = spoken })
        Gap(2.dp)
    }
}

@Composable
private fun ChainRowDetail(nav: Nav, model: AppModel, activity: Activity, chain: ChainKind, t: TxRow, wallets: List<WalletEntry>) {
    val body = when (chain) {
        ChainKind.BTC -> {
            val tip by model.btcTip.collectAsStateWithLifecycle()
            val now = androidx.compose.runtime.remember(t.status, t.updatedAt) { System.currentTimeMillis() }
            DetailBodies.btc(t, tip, now, model.coreNetwork)
        }
        ChainKind.SOLANA -> {
            val own by model.solanaAddresses.collectAsStateWithLifecycle()
            DetailBodies.tron(t, t.signedHere || t.txSender != null && t.txSender in own.values, model.coreNetwork)
        }
        ChainKind.TRON -> {
            val out = t.direction == Direction.OUT
            val sentByWallet by androidx.compose.runtime.produceState(false, t.id, t.status, t.updatedAt, t.txSender) {
                value = out && (t.signedHere || runCatching { model.tronSentByWallet(t.id) }.getOrDefault(false))
            }
            DetailBodies.tron(t, sentByWallet, model.coreNetwork)
        }
        ChainKind.ETH -> error("Ethereum's rows open in the Ethereum detail")
    }
    ChainTxDetail(nav, model, activity, t, body, wallets)
}

private fun detailAmount(t: TxRow): String = when (t.asset) {
    AssetId.USDC_SOL, AssetId.USDT_SOL, AssetId.USDC_ETH, AssetId.USDT_ETH, AssetId.USDT_TRON -> if (Money.isLess(t.amount, t.asset)) Money.amount(t.amount, t.asset) else Money.exact(t.amount, t.asset)
    AssetId.SOL, AssetId.ETH, AssetId.BTC, AssetId.TRX -> Money.amount(t.amount, t.asset)
}

private fun signedAmount(out: Boolean, t: TxRow): String {
    val a = detailAmount(t)
    if (a != Money.amount(t.amount, t.asset)) return (if (out) "\u2212" else "+") + a
    return if (Money.isLess(t.amount, t.asset)) a else (if (out) "\u2212" else "+") + a
}

@Composable
fun HistoryLoading(l: HistoryText.Lines?, online: Boolean = true) {
    if (!online) return
    Section {
        Gap(12.dp)
        Column(
            Modifier.fillMaxWidth().testTag(ActivityTags.FOOTER).semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
                contentDescription = l?.title ?: HistoryText.LOADING
            },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LoadingArc()
        }
        Gap(16.dp)
    }
}

object ActivityTags {
    const val STATE = "activity-history-state"
    const val FOOTER = "activity-history-footer"
}


@Composable
private fun TxFeeRow(model: AppModel, t: TxRow) {
    val shown = TxFee.of(t) ?: return
    val usd by model.amountUsd.collectAsStateWithLifecycle()
    val fee = FeeAsset.of(t.asset)
    if (shown.units == null) {
        androidx.compose.runtime.LaunchedEffect(t.hash) {
            when (fee) {
                FeeAsset.ETH -> model.backfillFee(t.hash)
                FeeAsset.TRX -> model.backfillTronFee(t.hash)
                FeeAsset.SOL, FeeAsset.BTC -> Unit
            }
        }
    }
    FeeRow(
        shown.label,
        shown.units?.let { FeeModel.display(it, fee, usd.feePrices(), usd.showUsd) },
        fit = if (fee == FeeAsset.SOL) null else TxFee.fit(fee),
    )
    if (fee == FeeAsset.SOL && t.asset != AssetId.SOL && t.raw != null &&
        (t.status == TxStatus.CONFIRMED || t.status == TxStatus.FINAL)) {
        val wallet = model.activeId
        val deposit by androidx.compose.runtime.produceState<java.math.BigInteger?>(null, wallet, t.hash, t.status) {
            value = model.solw.reader.tokenDeposit(wallet, t)
        }
        deposit?.let {
            FeeRow(
                AppText(R.string.detail_account_setup),
                FeeModel.display(it, fee, usd.feePrices(), usd.showUsd),
                splitGap = 8.dp,
            )
        }
    }
}

internal enum class DetailTone { INK, INK2, GREEN, WARN, DANGER }

@Composable
private fun DetailTone.color(): Color = when (this) {
    DetailTone.INK -> colors.ink
    DetailTone.INK2 -> colors.ink2
    DetailTone.GREEN -> colors.inGreen
    DetailTone.WARN -> colors.warn
    DetailTone.DANGER -> colors.danger
}

internal sealed interface DetailWho {
    data class Address(val label: String, val address: String, val copy: Boolean) : DetailWho
    data class Line(val text: String) : DetailWho
}

internal data class DetailBody(
    val title: String,
    val coin: String,
    val dir: Dir,
    val amount: String,
    val unit: String,
    val amountTone: DetailTone,
    val strike: Boolean,
    val status: String,
    val statusTone: DetailTone,
    val who: DetailWho?,
    val chain: ChainKind,
    val explorer: Boolean,
    val rows: List<DetailRows.Row>,
    val said: String? = null,
    val hash: Boolean = true,
)

internal object DetailBodies {
    fun btc(t: TxRow, tip: Long?, now: Long, network: Network): DetailBody {
        val out = t.direction == Direction.OUT
        val many = t.counterparty?.takeIf { it.startsWith(BtcLedger.MANY_INPUTS) }
        val who = t.counterparty
        return DetailBody(
            title = when {
                t.status == TxStatus.REJECTED -> AppText(R.string.row_not_sent)
                out -> OutWords.title(t)
                t.status == TxStatus.PENDING -> AppText(R.string.row_receiving)
                else -> OutWords.RECEIVED
            },
            coin = "BTC",
            dir = when {
                t.status == TxStatus.REJECTED -> Dir.FAILED
                t.status == TxStatus.PENDING || t.status == TxStatus.SIGNED || t.status == TxStatus.UNSEEN -> Dir.PENDING
                out -> Dir.OUT
                else -> Dir.IN
            },
            amount = signedAmount(out, t),
            unit = t.asset.symbol,
            amountTone = if (out) DetailTone.INK else DetailTone.GREEN,
            strike = t.status == TxStatus.REJECTED,
            status = when (t.status) {
                TxStatus.SIGNED, TxStatus.PENDING -> AppText(R.string.activity_pending)
                TxStatus.UNSEEN -> SendText.STILL_SENDING
                TxStatus.REJECTED -> AppText(R.string.detail_rejected_nothing, t.error ?: AppText(R.string.detail_no_reason))
                else -> BtcConfs.line(t.block, tip)
                    ?: if (t.status == TxStatus.FINAL || BtcConfs.final(t.block, tip)) TransactionStatusText.FINAL else TransactionStatusText.CONFIRMED
            },
            statusTone = when (t.status) {
                TxStatus.SIGNED, TxStatus.PENDING, TxStatus.UNSEEN -> DetailTone.WARN
                else -> DetailTone.INK2
            },
            who = when {
                who == BtcLedger.DATA_OUTPUT -> DetailWho.Line(AppText(R.string.detail_data_output))
                who != null && many == null -> DetailWho.Address(AppText(if (out) R.string.detail_to else R.string.detail_from), who, copy = out)
                many != null -> DetailWho.Line(AppText(R.string.detail_from_many, many.removePrefix(BtcLedger.MANY_INPUTS)))
                else -> null
            },
            chain = ChainKind.BTC,
            explorer = Explorers.of(ChainKind.BTC).shows(t.status, t.hash),
            rows = DetailRows.rows(
                DetailRows.network(ChainKind.BTC, network),
                TxDetailText.date(t),
                confirmations = DetailRows.confirmations(t.status, t.block, tip),
            ),
        )
    }

    fun tron(t: TxRow, copy: Boolean, network: Network): DetailBody {
        val out = t.direction == Direction.OUT
        val sym = t.asset.symbol
        val ended = t.status == TxStatus.REJECTED || t.status == TxStatus.EXPIRED
        val solana = t.asset.chain == ChainKind.SOLANA
        val block = t.block?.takeUnless { solana }?.let { "%,d".format(it) }
        return DetailBody(
            title = when {
                ended -> AppText(R.string.row_not_sent)
                t.status == TxStatus.FAILED -> AppText(R.string.row_failed)
                out -> OutWords.title(t)
                else -> OutWords.RECEIVED
            },
            coin = HomeFormat.coin(t.asset),
            dir = when {
                ended -> Dir.ENDED
                t.status == TxStatus.FAILED -> Dir.FAILED
                t.status.inFlight -> Dir.PENDING
                out -> Dir.OUT
                else -> Dir.IN
            },
            amount = if (ended) detailAmount(t) else signedAmount(out, t),
            unit = sym,
            amountTone = if (ended) DetailTone.INK2 else if (out) DetailTone.INK else DetailTone.GREEN,
            strike = ended,
            status = when (t.status) {
                TxStatus.SIGNED, TxStatus.PENDING -> AppText(R.string.detail_waiting)
                TxStatus.UNSEEN -> if (solana) AppText(R.string.detail_waiting) else SendText.STILL_SENDING
                TxStatus.REJECTED -> AppText(R.string.detail_rejected_short)
                TxStatus.EXPIRED -> AppText(R.string.detail_expired_short)
                TxStatus.FAILED -> block?.let { AppText(R.string.detail_failed_in_fee, it.toString()) } ?: AppText(R.string.detail_failed_fee)
                TxStatus.CONFIRMED -> TransactionStatusText.CONFIRMED
                else -> TransactionStatusText.FINAL
            },
            statusTone = when (t.status) {
                TxStatus.SIGNED, TxStatus.PENDING, TxStatus.UNSEEN -> DetailTone.WARN
                TxStatus.FAILED -> DetailTone.DANGER
                else -> DetailTone.INK2
            },
            who = t.counterparty?.let { DetailWho.Address(AppText(if (out) R.string.detail_to else R.string.detail_from), it, copy) },
            chain = t.asset.chain,
            explorer = Explorers.of(t.asset.chain).shows(t.status, t.hash),
            rows = DetailRows.rows(
                DetailRows.network(t.asset.chain, network),
                TxDetailText.date(t),
                confirmations = null,
            ),
        )
    }
}

@Composable
private fun ChainTxDetail(
    nav: Nav,
    model: AppModel,
    activity: Activity,
    t: TxRow,
    d: DetailBody,
    wallets: List<WalletEntry>,
    tight: Boolean = false,
    liveStatus: Boolean = false,
    statusExtra: @Composable () -> Unit = {},
    afterStatus: @Composable () -> Unit = {},
    bottom: (@Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit)? = null,
    status: SendStatusUi? = null,
) {
    @Composable fun g(dp: androidx.compose.ui.unit.Dp) = if (tight) Tight.gap(dp) else dp
    val withStatus: (@Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit)? = if (bottom == null) null else ({ status?.bottom?.invoke(); bottom() })
    Screen(pane = d.title, title = d.title, onBack = { nav.back() }, bottom = withStatus, chip = status?.chipView) {
        Section {
            Gap(g(8.dp))
            CoinIcon(d.coin, d.dir, if (tight) Tight.coin() else 56.dp, colors.page)
            Gap(g(12.dp))
            val usdIn by model.amountUsd.collectAsStateWithLifecycle()
            BigAmount(d.amount, d.unit, d.amountTone.color(), strike = d.strike, usd = usdIn.of(t.amount, t.asset), said = d.said, sats = app.flickwallet.model.BtcSats.line(t.amount, t.asset))
            Gap(g(6.dp))
            if (liveStatus) {
                androidx.compose.foundation.layout.Column(Modifier.semantics(mergeDescendants = true) { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }) {
                    Txt(d.status, T.body, d.statusTone.color())
                    statusExtra()
                }
            } else {
                Txt(d.status, T.body, d.statusTone.color())
            }
            afterStatus()
            Gap(g(16.dp))
            Divider(0.dp)
        }
        when (val w = d.who) {
            is DetailWho.Line -> {
                Gap(g(16.dp))
                Section { Txt(w.text, T.body) }
            }
            is DetailWho.Address -> {
                Gap(g(16.dp))
                var open by androidx.compose.runtime.saveable.rememberSaveable(w.address) { androidx.compose.runtime.mutableStateOf(false) }
                val btcOwn by model.btcOwn.collectAsStateWithLifecycle()
                RecipientRow(
                    label = w.label,
                    address = w.address,
                    ownName = WalletRules.ownWalletAt(w.address, wallets, btcOwn)?.name,
                    chain = d.chain,
                    activity = activity.takeIf { w.copy },
                    expanded = open,
                    onToggle = { open = !open },
                )
            }
            null -> {}
        }
        if (d.hash) {
            Gap(8.dp)
            var txOpen by androidx.compose.runtime.saveable.rememberSaveable(t.hash) { androidx.compose.runtime.mutableStateOf(false) }
            TransactionIdFrameBlock(
                model, nav, activity, t.hash, explorer = d.explorer,
                expanded = txOpen, onToggle = { txOpen = !txOpen }, chain = d.chain,
            )
            Gap(28.dp)
            Section { Divider(0.dp) }
            Gap(16.dp)
        } else {
            Gap(16.dp)
        }
        Card {
            d.rows.forEach { LabelValue(it.label, it.value) }
            TxFeeRow(model, t)
        }
        Gap(16.dp)
    }
}
