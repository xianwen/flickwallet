package app.flickwallet.screens

import app.flickwallet.R
import app.flickwallet.model.AppText
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.model.ActivityFilter
import app.flickwallet.model.ActivityFilters
import app.flickwallet.model.AppModel
import app.flickwallet.model.HistoryText
import app.flickwallet.model.RowUi
import app.flickwallet.model.TimeRange
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.CoinIcon
import app.flickwallet.ui.DateHeader
import app.flickwallet.ui.Dir
import app.flickwallet.ui.Icon
import app.flickwallet.ui.IconButton
import app.flickwallet.ui.Icons
import app.flickwallet.ui.LoadingArc
import app.flickwallet.ui.OptionSheet
import app.flickwallet.ui.Screen
import app.flickwallet.ui.SecondaryButton
import app.flickwallet.ui.SheetOption
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.ui.AddressText
import app.flickwallet.ui.shortAddress
import app.flickwallet.ui.NameWithAddress
import app.flickwallet.ui.nameSnippet
import app.flickwallet.ui.LocalUiWords
import app.flickwallet.ui.spokenNameWithAddress
import app.flickwallet.model.spokenAmount
import app.flickwallet.ui.AmountTxt

import app.flickwallet.LocalPull
import app.flickwallet.model.ActivityItem
import app.flickwallet.model.ActivityItems
import app.flickwallet.nav.RowOrigins
import app.flickwallet.ui.FlickTextField
import app.flickwallet.ui.NavBarSpace
internal enum class ActivitySheet { ASSET, TIME }

object ActivityFilterText {
    val ALL_ASSETS: String get() = AppText(R.string.activity_all_assets)
    val ASSET: String get() = AppText(R.string.activity_asset)
    val TIME: String get() = AppText(R.string.activity_time)
    val PLACEHOLDER: String get() = AppText(R.string.activity_search_placeholder)
    val PASTE: String get() = AppText(R.string.action_paste)
    val NO_MATCH: String get() = AppText(R.string.activity_no_match)
    val CLEAR_FILTERS: String get() = AppText(R.string.activity_clear_filters)
    val CLEAR_SEARCH: String get() = AppText(R.string.activity_clear_search)
    val SEARCH: String get() = AppText(R.string.activity_search)
    val FILTER_ON: String get() = AppText(R.string.activity_filter_on)
    val CLEAR_ASSET: String get() = AppText(R.string.activity_clear_asset)
    val CLEAR_TIME: String get() = AppText(R.string.activity_clear_time)
    val NETWORK: String get() = AppText(R.string.activity_network)
    val ALL_NETWORKS: String get() = AppText(R.string.activity_all_networks)
    val CLEAR_NETWORK: String get() = AppText(R.string.activity_clear_network)

    const val MAX_QUERY = 256
}

object ActivityFilterTags {
    const val BAR = "activity-filter-bar"
    const val ASSET_CHIP = "activity-asset-chip"
    const val TIME_CHIP = "activity-time-chip"
    const val NETWORK_CHIP = "activity-network-chip"
    const val FIELD = "activity-search-field"
    const val EMPTY = "activity-no-match"
    const val ROW = "activity-row"
}

private fun lineIcon(name: String, stroke: Float, vararg paths: String): ImageVector = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
    paths.forEach { d ->
        addPath(
            androidx.compose.ui.graphics.vector.PathParser().parsePathString(d).toNodes(),
            stroke = SolidColor(Color.Black), strokeLineWidth = stroke,
            strokeLineCap = androidx.compose.ui.graphics.StrokeCap.Round, strokeLineJoin = androidx.compose.ui.graphics.StrokeJoin.Round,
        )
    }
}.build()

private val SearchIcon: ImageVector = lineIcon("search", 1.8f, "M10.5 4 A6.5 6.5 0 1 1 10.49 4 Z", "M15.5 15.5 L20 20")

internal val StackIcon: ImageVector = lineIcon("stack", 1.8f, "M12 4 L20 8 L12 12 L4 8 Z", "M4 12 L12 16 L20 12", "M4 16 L12 20 L20 16")

@Composable
fun ActivityScreen(nav: Nav, model: AppModel) {
    val pull = LocalPull.current
    val all by model.activityAll.collectAsStateWithLifecycle()
    val wallet by model.wallet.collectAsStateWithLifecycle()
    val walletId = wallet?.id
    val activity = all?.takeIf { it.first == walletId }?.second ?: remember(walletId) { model.lastRowsOf(null) }
    val rows = activity.rows
    var filter by rememberSaveable(walletId, stateSaver = remember(walletId) { ActivityFilter.saver(walletId) }) { mutableStateOf(ActivityFilter()) }
    var expanded by rememberSaveable(walletId, stateSaver = ExpandedSaver) { mutableStateOf(emptySet<String>()) }
    val home by model.home.collectAsStateWithLifecycle()
    val history by model.history.collectAsStateWithLifecycle()
    val running by model.historyRunning.collectAsStateWithLifecycle()
    val loading = HistoryText.of(history, running, System.currentTimeMillis())
    val online by model.online.collectAsStateWithLifecycle()
    val status by model.walletStatus.collectAsStateWithLifecycle()
    val showBnb = model.coreNetwork == app.flickwallet.core.Network.MAINNET &&
        (filter.asset == null || filter.asset?.chain == app.flickwallet.core.ChainKind.BNB)
    val slot = HistoryText.mixedSlot(!activity.isEmpty, status?.takeIf { it.walletId == walletId }?.chains)

    val idle = !filter.searching && !filter.chipsActive
    val initial = remember { if (idle) activity.items else ActivityItems.filtered(rows, activity.hidden, filter, System.currentTimeMillis()) }
    val filtered by produceState(initial, activity, filter) {
        if (!filter.searching && !filter.chipsActive) value = activity.items
        else value = withContext(Dispatchers.Default) { ActivityItems.filtered(rows, activity.hidden, filter, System.currentTimeMillis()) }
    }
    val items = if (idle) activity.items else filtered
    val shown = remember(items, expanded) { ActivityItems.flatten(items, expanded) }
    val assets = remember(activity) { ActivityFilters.assetsIn(rows + activity.hidden) }
    val list = model.activityList
    LaunchedEffect(list, walletId) {
        snapshotFlow { filter.copy(searching = false) }.drop(1).collect { list.scrollToItem(0) }
    }

    var sheet by remember { mutableStateOf<ActivitySheet?>(null) }
    val chipScope = filter.asset?.let { setOf(it.chain) }
    val (_, chip) = rememberScreenChip(model, chipScope)
    var statusSheet by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { model.readOnScreenOpen() }
    if (statusSheet) ScreenStatusSheet(model, chipScope, chip, fromSend = false, onClose = { statusSheet = false }, onServers = {
        statusSheet = false
        nav.push(Route.Endpoints)
    }, onRefresh = {
        statusSheet = false
        pull()
    })
    var openKeyboard by remember { mutableStateOf(false) }
    val closeSearch = { filter = filter.copy(searching = false, query = "") }

    Screen(
        pane = AppText(R.string.activity_title),
        title = if (filter.searching) null else AppText(R.string.activity_title),
        onBack = if (filter.searching) null else ({ nav.back() }),
        onSystemBack = if (filter.searching) closeSearch else null,
        scroll = false,
        gradient = true,
        listFade = true,
        chip = if (filter.searching) null else chip?.let { c -> { StatusChipView(c, { statusSheet = true }) } },
    ) {
        ScreenRefreshAnnouncer(model, chipScope)
        if (filter.searching) {
            SearchRow(
                query = filter.query,
                onQuery = { filter = filter.copy(query = it) },
                onBack = closeSearch,
                focus = openKeyboard,
                onFocused = { openKeyboard = false },
            )
        } else if (rows.isNotEmpty()) {
            FilterBar(
                filter = filter,
                onAsset = { sheet = ActivitySheet.ASSET },
                onTime = { sheet = ActivitySheet.TIME },
                onClearAsset = { filter = filter.copy(asset = null) },
                onClearTime = { filter = filter.copy(time = TimeRange.ALL) },
                onSearch = {
                    openKeyboard = true
                    filter = filter.copy(searching = true, query = "")
                },
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val three = threeLines(remember(activity) { rows + activity.hidden })
            PullRefreshBox(refreshing = home?.refreshing == true, onRefresh = { pull() }, Modifier.fillMaxSize(), enabled = home != null, busyDisc = false) {
                LazyColumn(Modifier.fillMaxSize(), state = list) {
                    item(key = "sheet-top", contentType = "sheet-top") {
                        val slotModifier = Modifier.fillMaxWidth().heightIn(min = SLOT_HEIGHT).testTag(ActivityTags.STATE).padding(horizontal = Shapes.gutter, vertical = 12.dp)
                        if (showBnb) {
                            BnbCoverage(model, filter.asset, activity.isEmpty) { pull() }
                        }
                        if (filter.asset == null || !showBnb) when (slot) {
                            HistoryText.Slot.LOADING -> Row(
                                slotModifier.semantics { contentDescription = HistoryText.LOADING },
                                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                            ) { LoadingArc() }
                            HistoryText.Slot.EMPTY -> if (!showBnb) Row(slotModifier, verticalAlignment = Alignment.CenterVertically) { Txt(HistoryText.EMPTY, T.body, colors.ink2) }
                            HistoryText.Slot.UNAVAILABLE -> Row(slotModifier, verticalAlignment = Alignment.CenterVertically) { UnavailableLine({ pull() }, online = online) }
                            else -> Spacer(Modifier.height(0.dp))
                        }
                    }
                    activityLines(shown, three, if (filter.searching) filter.query else "", expanded, { k -> expanded = if (k in expanded) expanded - k else expanded + k }) { id -> nav.push(Route.TxDetail(id)) }
                    item(key = "sheet-end", contentType = "sheet-end") {
                        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                            if (HistoryText.footer(!activity.isEmpty, history, loading, model.historyOn)) HistoryLoading(loading, online)
                        }
                        NavBarSpace()
                    }
                }
            }
            val scrolled by remember(list) { derivedStateOf { list.canScrollBackward } }
            val more by remember(list) { derivedStateOf { list.canScrollForward } }
            if (!activity.isEmpty) TopFade(scrolled)
            BottomFade(more, Modifier.align(Alignment.BottomCenter))
            if (!activity.isEmpty && shown.isEmpty()) {
                NoMatch(
                    searching = filter.searching,
                    onClear = {
                        filter = if (filter.searching) filter.copy(query = "") else filter.copy(asset = null, time = TimeRange.ALL)
                    },
                )
            }
        }
    }

    when (sheet) {
        ActivitySheet.ASSET -> OptionSheet(ActivityFilterText.ASSET, onClose = { sheet = null }) { close ->
            SheetOption(
                selected = filter.asset == null,
                onClick = { filter = filter.copy(asset = null); close() },
                said = ActivityFilterText.ALL_ASSETS,
                lead = { Box(Modifier.size(32.dp).clip(CircleShape).background(colors.mutedBg), contentAlignment = Alignment.Center) { Icon(StackIcon, colors.ink, 18.dp) } },
            ) { Txt(ActivityFilterText.ALL_ASSETS, T.body, colors.ink) }
            assets.forEach { a ->
                SheetOption(
                    selected = filter.asset == a,
                    onClick = { filter = filter.copy(asset = a); close() },
                    said = HomeFormat.fullName(a, app.flickwallet.model.AppFormatWords.current),
                    lead = { CoinIcon(HomeFormat.coin(a), size = 32.dp) },
                ) {
                    Txt(HomeFormat.name(a), T.body, colors.ink, maxLines = 1)
                    HomeFormat.network(a)?.let {
                        Spacer(Modifier.width(6.dp))
                        Txt(it, T.meta, colors.ink2, maxLines = 1)
                    }
                }
            }
        }
        ActivitySheet.TIME -> OptionSheet(ActivityFilterText.TIME, onClose = { sheet = null }) { close ->
            TimeRange.entries.forEach { t ->
                SheetOption(selected = filter.time == t, onClick = { filter = filter.copy(time = t); close() }, said = t.sheet) {
                    Txt(t.sheet, T.body, colors.ink)
                }
            }
        }
        null -> Unit
    }
}

@Composable
private fun FilterBar(
    filter: ActivityFilter,
    onAsset: () -> Unit,
    onTime: () -> Unit,
    onClearAsset: () -> Unit,
    onClearTime: () -> Unit,
    onSearch: () -> Unit,
) {
    val scroll = rememberScrollState()
    LaunchedEffect(filter.asset) { if (filter.asset != null) scroll.animateScrollTo(0) }
    LaunchedEffect(filter.time) { if (filter.time != TimeRange.ALL) scroll.animateScrollTo(scroll.maxValue) }
    val fadePx = with(LocalDensity.current) { 24.dp.toPx() }
    Row(Modifier.fillMaxWidth().testTag(ActivityFilterTags.BAR).padding(end = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f)
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    if (scroll.value > 0) drawRect(Brush.horizontalGradient(0f to Color.Transparent, 1f to Color.Black, startX = 0f, endX = fadePx), blendMode = BlendMode.DstIn)
                    if (scroll.value < scroll.maxValue) drawRect(Brush.horizontalGradient(0f to Color.Black, 1f to Color.Transparent, startX = size.width - fadePx, endX = size.width), blendMode = BlendMode.DstIn)
                }
                .horizontalScroll(scroll)
                .padding(start = Shapes.gutter, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val asset = filter.asset
            val compact = asset?.pegged == true
            FilterChip(
                label = asset?.let { if (it.pegged) it.symbol else ActivityFilters.label(it) } ?: ActivityFilterText.ALL_ASSETS,
                said = "${ActivityFilterText.ASSET}: ${asset?.let(HomeFormat::fullName) ?: ActivityFilterText.ALL_ASSETS}",
                on = asset != null, clearSaid = ActivityFilterText.CLEAR_ASSET, onOpen = onAsset, onClear = onClearAsset,
                modifier = Modifier.testTag(ActivityFilterTags.ASSET_CHIP), compact = compact,
            )
            FilterChip(
                label = filter.time.chip,
                said = "${ActivityFilterText.TIME}: ${filter.time.sheet}",
                on = filter.time != TimeRange.ALL, clearSaid = ActivityFilterText.CLEAR_TIME, onOpen = onTime, onClear = onClearTime,
                modifier = Modifier.testTag(ActivityFilterTags.TIME_CHIP), compact = compact,
            )
        }
        Spacer(Modifier.width(4.dp))
        IconButton(SearchIcon, ActivityFilterText.SEARCH, onSearch)
    }
}

@Composable
internal fun FilterChip(label: String, said: String, on: Boolean, clearSaid: String, onOpen: () -> Unit, onClear: () -> Unit, modifier: Modifier = Modifier, compact: Boolean = false) {
    val c = colors
    val fill = if (on) c.mutedBg else Color.White.copy(alpha = 0.05f)
    val edge = if (on) c.accentText else c.line
    val fg = if (on) c.accentText else c.ink
    val scale = LocalConfiguration.current.fontScale
    Row(
        modifier.heightIn(min = 48.dp)
            .drawBehind {
                val inset = 4.dp.toPx()
                val h = size.height - 2 * inset
                val r = CornerRadius(h / 2, h / 2)
                drawRoundRect(fill, Offset(0f, inset), Size(size.width, h), r)
                val sw = 1.dp.toPx()
                drawRoundRect(edge, Offset(sw / 2, inset + sw / 2), Size(size.width - sw, h - sw), CornerRadius(r.x - sw / 2, r.y - sw / 2), style = Stroke(sw))
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp, topEnd = if (on) 0.dp else 24.dp, bottomEnd = if (on) 0.dp else 24.dp))
                .clickable(role = Role.Button, onClick = onOpen)
                .clearAndSetSemantics {
                    contentDescription = said
                    role = Role.Button
                    if (on) stateDescription = ActivityFilterText.FILTER_ON
                    onClick { onOpen(); true }
                }
                .padding(start = if (compact) 10.dp else 14.dp, end = if (on) 0.dp else if (compact) 8.dp else 12.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Txt(label, if (compact) T.meta else T.ui, fg, maxLines = 1)
            if (!on) {
                Spacer(Modifier.width(6.dp))
                Icon(Icons.ChevronDown, fg, 18.dp * scale)
            }
        }
        if (on) {
            Box(
                Modifier.width(44.dp).heightIn(min = 48.dp).clip(RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp))
                    .clickable(role = Role.Button, onClick = onClear)
                    .semantics { contentDescription = clearSaid },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Close, fg, 18.dp * scale) }
        }
    }
}

@Composable
private fun SearchRow(query: String, onQuery: (String) -> Unit, onBack: () -> Unit, focus: Boolean, onFocused: () -> Unit) {
    val c = colors
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val requester = remember { FocusRequester() }
    var value by remember { mutableStateOf(TextFieldValue(query, TextRange(query.length))) }
    if (value.text != query) value = TextFieldValue(query, TextRange(query.length))
    LaunchedEffect(focus) {
        if (focus) {
            requester.requestFocus()
            keyboard?.show()
            onFocused()
        }
    }
    var fieldW by remember { mutableIntStateOf(0) }
    var textW by remember { mutableIntStateOf(0) }
    val fadePx = with(LocalDensity.current) { 24.dp.toPx() }
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 8.dp, end = Shapes.gutter, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(Icons.Back, AppText(R.string.ui_back), onBack)
        Spacer(Modifier.width(4.dp))
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(c.field)
                .drawWithContent {
                    drawContent()
                    val sw = 1.dp.toPx()
                    drawRoundRect(c.line, Offset(sw / 2, sw / 2), Size(size.width - sw, size.height - sw), CornerRadius(size.height / 2), style = Stroke(sw))
                }
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FlickTextField(
                value = value,
                onValueChange = { v ->
                    val cut = if (v.text.length > ActivityFilterText.MAX_QUERY) v.copy(text = v.text.take(ActivityFilterText.MAX_QUERY)) else v
                    value = cut
                    if (cut.text != query) onQuery(cut.text)
                },
                modifier = Modifier.weight(1f).focusRequester(requester).testTag(ActivityFilterTags.FIELD)
                    .semantics { contentDescription = ActivityFilterText.SEARCH },
                singleLine = true,
                textStyle = T.body.copy(color = c.ink),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, keyboardType = KeyboardType.Text, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                onTextLayout = { textW = it.size.width },
                decorationBox = { inner ->
                    Box(
                        Modifier.fillMaxWidth().onSizeChanged { fieldW = it.width }
                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                            .drawWithContent {
                                drawContent()
                                if (textW > fieldW && value.text.isNotEmpty()) {
                                    drawRect(Brush.horizontalGradient(0f to Color.Transparent, 1f to Color.Black, startX = 0f, endX = fadePx), blendMode = BlendMode.DstIn)
                                }
                            },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (value.text.isEmpty()) Txt(ActivityFilterText.PLACEHOLDER, T.body, c.ink2, maxLines = 1, speak = false)
                        inner()
                    }
                },
            )
            if (value.text.isEmpty()) {
                Box(
                    Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(18.dp))
                        .clickable(role = Role.Button) {
                            val clip = context.getSystemService(ClipboardManager::class.java)
                            val text = runCatching { clip.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() }.getOrNull().orEmpty()
                                .replace('\n', ' ').replace('\r', ' ').trim().take(ActivityFilterText.MAX_QUERY)
                            if (text.isNotEmpty()) {
                                value = TextFieldValue(text, TextRange(text.length))
                                onQuery(text)
                            }
                            keyboard?.hide()
                        }
                        .padding(vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(18.dp)).background(c.mutedBg).padding(start = 10.dp, end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Paste, c.ink, 18.dp)
                        Spacer(Modifier.width(6.dp))
                        Txt(ActivityFilterText.PASTE, T.ui, c.ink, maxLines = 1)
                    }
                }
            } else {
                IconButton(Icons.Close, ActivityFilterText.CLEAR_SEARCH, {
                    value = TextFieldValue("")
                    onQuery("")
                })
            }
        }
    }
}

@Composable
private fun NoMatch(searching: Boolean, onClear: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val block = @Composable { m: Modifier ->
            Column(m.fillMaxWidth().testTag(ActivityFilterTags.EMPTY).padding(horizontal = Shapes.gutter), horizontalAlignment = Alignment.CenterHorizontally) {
                Txt(ActivityFilterText.NO_MATCH, T.body.copy(textAlign = TextAlign.Center), colors.ink)
                Spacer(Modifier.height(16.dp))
                SecondaryButton(if (searching) ActivityFilterText.CLEAR_SEARCH else ActivityFilterText.CLEAR_FILTERS, onClear)
            }
        }
        if (searching) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { block(Modifier) }
        else block(Modifier.padding(top = maxHeight * 0.3f))
    }
}

@Composable
private fun TopFade(on: Boolean) {
    val c = colors
    val density = LocalDensity.current
    var top by remember { mutableFloatStateOf(0f) }
    val end = with(density) { Shapes.gradientHeight.toPx() }
    Box(
        Modifier.fillMaxWidth().height(24.dp).onGloballyPositioned { top = it.boundsInRoot().top }
            .graphicsLayer { alpha = if (on) 1f else 0f }
            .drawBehind {
                val bg = lerp(c.bgTop, c.bgBottom, (top / end).coerceIn(0f, 1f))
                drawRect(Brush.verticalGradient(0f to bg, 1f to bg.copy(alpha = 0f)))
            },
    )
}

@Composable
private fun BottomFade(on: Boolean, modifier: Modifier) {
    val bg = colors.bgBottom
    Box(
        modifier.fillMaxWidth().height(40.dp).graphicsLayer { alpha = if (on) 1f else 0f }
            .drawBehind { drawRect(Brush.verticalGradient(0f to bg.copy(alpha = 0f), 1f to bg.copy(alpha = 0.75f))) },
    )
}

@Composable
private fun threeLines(rows: List<RowUi>): Boolean {
    val density = LocalDensity.current
    if (density.fontScale >= 1.5f) return true
    val resolver = androidx.compose.ui.platform.LocalFontFamilyResolver.current
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val widthPx = with(density) { (windowWidthDp() - Shapes.gutter * 2 - 52.dp).roundToPx() }
    val gap = with(density) { 12.dp.roundToPx() }
    val c = colors
    val key = Triple(widthPx, density.fontScale, density.density)
    val memos = uiMemos()
    val initial = memos.threeLines?.takeIf { it.first == key }?.second ?: (density.fontScale >= 1.3f)
    val answer by produceState(initial, rows, key) {
        value = withContext(Dispatchers.Default) {
            val measurer = androidx.compose.ui.text.TextMeasurer(resolver, density, layoutDirection, cacheSize = 0)
            val widths = HashMap<Any, Int>()
            fun w(t: AnnotatedString, style: androidx.compose.ui.text.TextStyle) =
                widths.getOrPut(t to style.fontSize) { measurer.measure(t, style, maxLines = 1, softWrap = false).size.width }
            rows.any { r ->
                val top = w(verbLine(r, c.ink, c.ink2), T.body) + gap + w(AnnotatedString(r.amount), T.body) > widthPx
                val shown = if (r.ownName == null) w(AnnotatedString(r.who), T.meta)
                else r.address?.let { w(AnnotatedString(nameSnippet(it)), T.meta) } ?: 0
                val bottom = shown + (r.usd?.let { gap + w(AnnotatedString(it), T.meta) } ?: 0) > widthPx
                top || bottom
            }
        }
        memos.threeLines = key to value
    }
    return answer
}

private fun verbLine(r: RowUi, verbColor: Color, timeColor: Color): AnnotatedString = buildAnnotatedString {
    pushStyle(SpanStyle(color = verbColor)); append(r.verb); pop()
    if (r.dir != Dir.PENDING && r.time.isNotEmpty()) {
        append(" ")
        pushStyle(SpanStyle(color = timeColor, fontSize = T.meta.fontSize)); append(r.time.replace(' ', ' ')); pop()
    }
}

private fun LazyListScope.activityLines(
    items: List<ActivityItem>, three: Boolean, query: String,
    expanded: Set<String>, onToggle: (String) -> Unit, onRow: (Long) -> Unit,
) {
    for (it in items) when (it) {
        is ActivityItem.Header -> item(key = it.key, contentType = "group") { DateHeader(RowUi.groupLabel(it.label), it.said) }
        is ActivityItem.Tx -> item(key = it.row.id, contentType = "tx") { ActivityLine(it.row, three, query) { onRow(it.row.id) } }
        is ActivityItem.HiddenLine -> item(key = it.key, contentType = "hidden") {
            HiddenLine(it.count, it.key in expanded) { onToggle(it.key) }
        }
    }
}

internal val ExpandedSaver = androidx.compose.runtime.saveable.Saver<Set<String>, ArrayList<String>>(
    save = { ArrayList(it) },
    restore = { it.toSet() },
)

private const val DASH = "—"

@Composable
internal fun ActivityLine(r: RowUi, three: Boolean, query: String, onClick: () -> Unit) {
    val c = colors
    val verbColor = when (r.tone) {
        RowUi.Tone.NORMAL -> c.ink
        RowUi.Tone.WARN -> c.warn
        RowUi.Tone.DANGER -> c.danger
    }
    val statusColor = when (r.tone) {
        RowUi.Tone.NORMAL -> c.ink2
        RowUi.Tone.WARN -> c.warn
        RowUi.Tone.DANGER -> c.danger
    }
    val amountColor = when {
        r.struck -> c.ink2
        r.received -> c.inGreen
        else -> c.ink
    }
    val said = listOfNotNull(
        r.verb, spokenAmount(r.amount), r.usd?.takeIf { it != DASH }?.let(::spokenAmount),
        if (r.ownName != null) AppText(R.string.ui_who_your_wallet, r.whoSaid, r.address?.let { spokenNameWithAddress(r.ownName, it, LocalUiWords.current) } ?: r.ownName) else if (r.spam) r.whoSaid.lowercase() else r.whoSaid.ifEmpty { null }, r.time.ifEmpty { null }, r.status,
    ).joinToString(", ")
    val pending = r.dir == Dir.PENDING
    val verb = verbLine(r, verbColor, c.ink2)
    val short = r.counterparty?.let(::shortAddress)
    val mark = query.isNotEmpty() && r.ownName == null && short != null && r.who.endsWith(short) && ActivityFilters.highlightsAddress(r.counterparty, query)
    val coords = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    val tap: () -> Unit = {
        android.os.Trace.beginAsyncSection("tap:detail", 0)
        coords[0]?.takeIf { it.isAttached }?.let { RowOrigins.put(r.id, it.boundsInRoot().center.y) }
        onClick()
    }
    val whoLine = @Composable { m: Modifier ->
        if (r.ownName != null && r.address != null) {
            NameWithAddress(r.ownName, nameSnippet(r.address), m)
        } else if (r.ownName != null) {
            val scale = LocalDensity.current.fontScale
            Row(m, verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Wallet, c.accentText, 16.dp * scale)
                Spacer(Modifier.width(4.dp))
                Txt(r.ownName, T.meta.copy(fontWeight = FontWeight.Medium), c.accentText, maxLines = 1)
            }
        } else if (mark && short != null) {
            val t = buildAnnotatedString {
                append(r.who.removeSuffix(short))
                pushStyle(SpanStyle(color = c.accentText, fontWeight = FontWeight.SemiBold)); append(short); pop()
            }
            AddressText(t, T.meta, c.ink2, m, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
        } else {
            AddressText(r.who, T.meta, if (r.spam) c.warn else c.ink2, m, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
        }
    }
    val lineH: Dp = with(LocalDensity.current) { T.body.lineHeight.toDp() }
    val hasWho = r.ownName != null || r.who.isNotEmpty()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).testTag(ActivityFilterTags.ROW)
            .onGloballyPositioned { coords[0] = it }
            .clickable(role = Role.Button, onClick = tap)
            .clearAndSetSemantics {
                contentDescription = said
                role = Role.Button
                onClick { tap(); true }
            }
            .padding(horizontal = Shapes.gutter, vertical = 8.dp),
        verticalAlignment = if (three) Alignment.Top else Alignment.CenterVertically,
    ) {
        Box(if (three) Modifier.padding(top = ((lineH * 2 - 40.dp) / 2).coerceAtLeast(0.dp)) else Modifier) { CoinIcon(r.symbol, r.dir) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (three) {
                BasicText(verb, style = T.body, softWrap = false, maxLines = 1)
                Row(verticalAlignment = Alignment.Bottom) {
                    AmountTxt(r.amount, T.body, amountColor, Modifier.weight(1f), strike = r.struck, maxLines = 1)
                    if (r.usd != null) Txt(r.usd, T.meta, c.ink2, Modifier.padding(start = 8.dp), maxLines = 1)
                }
                if (hasWho) whoLine(Modifier)
            } else {
                Row(verticalAlignment = Alignment.Bottom) {
                    BasicText(verb, Modifier.weight(1f), style = T.body, softWrap = false, maxLines = 1)
                    AmountTxt(r.amount, T.body.copy(textAlign = TextAlign.End), amountColor, Modifier.padding(start = 12.dp), strike = r.struck, maxLines = 1)
                }
                if (hasWho || r.usd != null) Row(verticalAlignment = Alignment.Bottom) {
                    if (hasWho) whoLine(Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
                    if (r.usd != null) Txt(r.usd, T.meta, c.ink2, Modifier.padding(start = 12.dp), maxLines = 1)
                }
            }
            if (pending && r.time.isNotEmpty()) Txt(r.time.replaceFirstChar { it.uppercase() }, T.meta, c.ink2)
            if (r.status != null) Txt(r.status, T.meta, statusColor)
        }
    }
}
