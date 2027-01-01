package app.flickwallet.screens

import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.Clipboard
import app.flickwallet.R
import app.flickwallet.core.ChainKind
import app.flickwallet.data.btc.BtcReceiveAddress
import app.flickwallet.model.AppModel
import app.flickwallet.model.BtcAddressSearch
import app.flickwallet.nav.Nav
import app.flickwallet.ui.AddressText
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.LightColors
import app.flickwallet.ui.NavBarSpace
import app.flickwallet.ui.Screen
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.address
import app.flickwallet.ui.colors
import app.flickwallet.ui.shortAddress
import kotlinx.coroutines.delay
import java.util.Locale

enum class AddressTab { USED, UNUSED }

data class AddressRowUi(val index: Int, val address: String, val count: Int?, val current: Boolean, val balanceSat: Long?, val change: Boolean = false) {
    val loading: Boolean get() = count == null && !current

    val short: String get() = shortAddress(address)

    val spent: Boolean get() = balanceSat == 0L

    val funded: Boolean get() = (balanceSat ?: 0L) > 0L

    val key: String get() = (if (change) "c" else "r") + index
}

object BtcAddressList {
    fun rows(all: List<BtcReceiveAddress>, current: String?, tab: AddressTab): List<AddressRowUi> = branchRows(all.filterNot { it.change }, current, tab)

    fun changeRows(all: List<BtcReceiveAddress>): List<AddressRowUi> =
        branchRows(all.filter { it.change }, current = null, tab = AddressTab.USED)

    private fun branchRows(all: List<BtcReceiveAddress>, current: String?, tab: AddressTab): List<AddressRowUi> = when (tab) {
        AddressTab.USED -> all.filter { it.used }
            .map { AddressRowUi(it.index, it.address, it.txCount, current = false, balanceSat = it.balanceSat, change = it.change) }
            .sortedWith(compareByDescending<AddressRowUi> { it.funded }.thenByDescending { it.index })
        AddressTab.UNUSED -> all.filterNot { it.used }.sortedByDescending { it.index }
            .map { AddressRowUi(it.index, it.address, it.txCount, current = current != null && it.address == current, balanceSat = null, change = it.change) }
    }

    fun sats(n: Long): String = String.format(Locale.ROOT, "%,d", n)
}

object BtcAddressTags {
    const val ENTRY = "receive-btc-addresses"
    const val PAGER = "btc-addresses-pager"
    const val USED = "btc-addresses-used"
    const val NONE = "btc-addresses-none"
    const val UNUSED = "btc-addresses-unused"
    private fun b(change: Boolean) = if (change) "change-" else ""
    fun row(index: Int, change: Boolean = false) = "btc-address-${b(change)}$index"
    fun copy(index: Int, change: Boolean = false) = "btc-address-copy-${b(change)}$index"
    fun qr(index: Int, change: Boolean = false) = "btc-address-qr-${b(change)}$index"
    fun index(index: Int, change: Boolean = false) = "btc-address-index-${b(change)}$index"
    fun count(index: Int, change: Boolean = false) = "btc-address-count-${b(change)}$index"
    fun countLoading(index: Int, change: Boolean = false) = "btc-address-count-loading-${b(change)}$index"
    fun balanceLoading(index: Int, change: Boolean = false) = "btc-address-balance-loading-${b(change)}$index"
    fun balance(index: Int, change: Boolean = false) = "btc-address-balance-${b(change)}$index"
    fun address(index: Int, change: Boolean = false) = "btc-address-text-${b(change)}$index"
    fun none(change: Boolean) = if (change) "btc-addresses-none-change" else NONE
    fun section(change: Boolean) = "btc-addresses-section-${if (change) "change" else "receive"}"

}

internal val RAIL = 21.dp
internal val COUNT_RAIL = 65.dp
private val ROW_MIN = 55.dp
private val SECTION_HEADER = 44.dp
private val ROW_TEXT_END = 108.dp

internal val ADDRESS_LINE1: TextStyle = T.meta.copy(fontSize = 14.sp, lineHeight = 14.sp * 1.35f)

internal val ADDRESS_TEXT: TextStyle = TextStyle(
    fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 16.sp * 1.35f,
).address()

internal val ROW_META: TextStyle = ADDRESS_LINE1.copy(fontSize = 15.sp, lineHeight = 15.sp * 1.35f)
internal val ROW_ADDRESS: TextStyle = ADDRESS_TEXT.copy(fontSize = 17.sp, lineHeight = 17.sp * 1.35f)

internal const val SPENT_DARK_ARGB = 0xFFABB7C3
private val SPENT_DARK = Color(SPENT_DARK_ARGB)

@Composable
private fun spentInk(): Color = if (colors === LightColors) colors.ink3 else SPENT_DARK

@Composable
private fun currentInk(): Color = if (colors === LightColors) colors.accentText else MINT

@Composable
fun BtcAddressesScreen(nav: Nav, model: AppModel) {
    val wallet by model.wallet.collectAsStateWithLifecycle()
    val list by model.walletList.collectAsStateWithLifecycle()
    val tip by model.btcTip.collectAsStateWithLifecycle()
    val receive by model.btcReceive.collectAsStateWithLifecycle()
    val w = wallet ?: return
    val wName = model.shownName(w.id, w.name)
    val entry = list.firstOrNull { it.id == w.id }
    val current = receive?.get(w.id)
    val reads by model.btc.reads.collectAsStateWithLifecycle()
    val all by produceState<List<BtcReceiveAddress>?>(null, entry, tip, current, reads) {
        value = entry?.let { model.btc.receiveAddresses(it) }.orEmpty()
    }
    var query by rememberSaveable { mutableStateOf("") }
    var fieldFocused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val back: () -> Unit = {
        if (query.isNotEmpty() || fieldFocused) {
            query = ""
            focus.clearFocus()
        } else nav.back()
    }
    var sheet by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val testnet = testnetPill(model.net.testnetRowValue)
    val title = stringResource(R.string.addresses_btc)
    Screen(pane = title, title = title, onBack = back, gradient = true, scroll = false, listFade = true) {
        BtcAddressesBody(all, current, query = query, onQuery = { query = it }, onFieldFocus = { fieldFocused = it }) { sheet = it to (it == current) }
    }
    sheet?.let { (a, isCurrent) ->
        chainAddresses(mapOf(ChainKind.BTC to a)).firstOrNull()?.let { c -> ReceiveQrSheet(wName, c, testnet, rotates = isCurrent) { sheet = null } }
    }
}

@Composable
internal fun BtcAddressesBody(
    all: List<BtcReceiveAddress>?,
    current: String?,
    query: String = "",
    onQuery: (String) -> Unit = {},
    onFieldFocus: (Boolean) -> Unit = {},
    onQr: (String) -> Unit,
) {
    val pager = rememberPagerState { AddressTab.entries.size }
    val scope = rememberCoroutineScope()
    val tab = AddressTab.entries[pager.settledPage]
    val shown by pager.rememberShownPage()
    val filtering = BtcAddressSearch.filtering(query)
    val pages = remember(all, current, query) {
        fun matches(rows: List<AddressRowUi>) = rows.mapNotNull { row ->
            BtcAddressSearch.hits(query, row.address)?.let { row to it }
        }
        AddressTab.entries.map { page ->
            val receive = all?.let { matches(BtcAddressList.rows(it, current, page)) }
            val change = if (all != null && page == AddressTab.USED) BtcAddressList.changeRows(all) else emptyList()
            AddressPage(receive, matches(change), change.isNotEmpty())
        }
    }
    Column(Modifier.fillMaxSize()) {
        AddressTabs(tab, AddressTab.entries[shown]) { target -> scope.launch { pager.scrollToPage(target.ordinal) } }
        val tabWord = stringResource(if (tab == AddressTab.USED) R.string.addresses_used else R.string.addresses_unused)
        val count = pages[tab.ordinal].run { receive?.let { it.size + change.size } }
        val counted = if (filtering && count != null) {
            stringResource(if (count == 1) R.string.addresses_results_one else R.string.addresses_results_many, tabWord, count)
        } else ""
        Box(Modifier.fillMaxWidth().height(12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite; contentDescription = counted }.testTag(BtcAddressSearchTags.COUNT))
        BtcAddressSearchField(
            query, onQuery,
            label = stringResource(R.string.addresses_search),
            clearLabel = stringResource(R.string.activity_clear_search),
            modifier = Modifier.padding(horizontal = RAIL).fillMaxWidth().onFocusChanged { onFieldFocus(it.hasFocus) },
        )
        HorizontalPager(
            state = pager,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag(BtcAddressTags.PAGER),
        ) { index ->
            val page = AddressTab.entries[index]
            val (receive, change, grouped) = pages[index]
            val scroll = rememberScrollState()
            LaunchedEffect(query, tab) { scroll.scrollTo(0) }
            val visibility = if (page == tab) Modifier else Modifier.clearAndSetSemantics {}
            Column(Modifier.fillMaxSize().then(visibility)) {
                if (!grouped) Spacer(Modifier.height(12.dp))
                Column(Modifier.weight(1f).fillMaxWidth().clipToBounds().verticalScroll(scroll)) {
                    if (receive != null) {
                        AddressGroup(receive, false, grouped, filtering, page, onQr)
                        if (grouped) AddressGroup(change, true, true, filtering, page, onQr)
                    }
                    NavBarSpace()
                }
            }
        }
    }
}

private data class AddressPage(
    val receive: List<Pair<AddressRowUi, List<IntRange>>>?,
    val change: List<Pair<AddressRowUi, List<IntRange>>>,
    val grouped: Boolean,
)

@Composable
private fun AddressGroup(
    rows: List<Pair<AddressRowUi, List<IntRange>>>,
    change: Boolean,
    grouped: Boolean,
    filtering: Boolean,
    tab: AddressTab,
    onQr: (String) -> Unit,
) {
    if (grouped) {
        val name = stringResource(if (change) R.string.addresses_change else R.string.addresses_receive)
        Box(
            Modifier.fillMaxWidth().heightIn(min = SECTION_HEADER)
                .padding(horizontal = RAIL).padding(top = 4.dp)
                .clearAndSetSemantics { testTag = BtcAddressTags.section(change); heading(); contentDescription = name },
            contentAlignment = Alignment.CenterStart,
        ) {
            Txt(name, ROW_META.copy(fontWeight = FontWeight.SemiBold), if (colors === LightColors) colors.accentText else Color(0xFF83E7C5))
        }
    }
    if (rows.isEmpty()) {
        val word = stringResource(if (filtering) R.string.addresses_no_match else R.string.addresses_none)
        Txt(word, T.meta, colors.ink3, Modifier.padding(start = RAIL, top = 16.dp).testTag(BtcAddressTags.none(change)))
    }
    rows.forEach { (row, hits) ->
        androidx.compose.runtime.key(row.key) {
            AddressRow(row, if (filtering) hits else null, balanceSlot = tab == AddressTab.USED) { onQr(row.address) }
        }
    }
}

@Composable
private fun AddressTabs(tab: AddressTab, shown: AddressTab, onSelect: (AddressTab) -> Unit) {
    val label = stringResource(R.string.addresses_btc)
    Row(
        Modifier.padding(horizontal = RAIL).fillMaxWidth().heightIn(min = 48.dp).clip(CircleShape).background(colors.sunk)
            .padding(3.dp).semantics { contentDescription = label }.selectableGroup(),
    ) {
        for ((t, word, tag) in listOf(
            Triple(AddressTab.USED, stringResource(R.string.addresses_used), BtcAddressTags.USED),
            Triple(AddressTab.UNUSED, stringResource(R.string.addresses_unused), BtcAddressTags.UNUSED),
        )) {
            val on = t == shown
            Box(
                Modifier.weight(1f).heightIn(min = 42.dp).clip(CircleShape).then(if (on) Modifier.background(colors.mutedBg) else Modifier)
                    .testTag(tag).selectable(t == tab, role = Role.Tab) { onSelect(t) },
                contentAlignment = Alignment.Center,
            ) {
                Txt(word, if (on) T.ui.copy(fontWeight = FontWeight.SemiBold) else T.uiRegular, if (on) currentInk() else colors.ink2, maxLines = 1)
            }
        }
    }
}

@Composable
private fun CountPlaceholder(modifier: Modifier) {
    Box(modifier.size(width = 32.dp, height = 10.dp).clip(RoundedCornerShape(5.dp)).background(colors.ink3.copy(alpha = 0.35f)).clearAndSetSemantics {})
}

@Composable
private fun AddressRow(r: AddressRowUi, hits: List<IntRange>?, balanceSlot: Boolean, onQr: () -> Unit) {
    val view = LocalView.current
    var copied by remember { mutableStateOf(false) }
    var copies by remember { mutableIntStateOf(0) }
    LaunchedEffect(copies) { if (copies > 0) { delay(COPIED_MS); copied = false } }
    val clip = stringResource(R.string.send_address_btc)
    val copiedText = stringResource(R.string.receive_copied)
    val copy = {
        Clipboard.copyPublic(view.context, clip, r.address)
        copied = true
        copies++
        @Suppress("DEPRECATION")
        if (android.os.Build.VERSION.SDK_INT <= 32) view.announceForAccessibility(copiedText)
    }
    val countText = when {
        r.current -> stringResource(R.string.addresses_current)
        r.count == null -> null
        r.count == 1 -> stringResource(R.string.addresses_tx_one, 1)
        else -> stringResource(R.string.addresses_tx_many, r.count)
    }
    val balanceText = r.balanceSat?.let { stringResource(R.string.addresses_sats, BtcAddressList.sats(it)) }
    val spoken = stringResource(if (r.change) R.string.addresses_row_spoken_change else R.string.addresses_row_spoken_receive, r.index, r.address.takeLast(4))
    val said = listOfNotNull(spoken, countText, balanceText).joinToString(", ")
    val showQr = stringResource(R.string.receive_show_qr, "Bitcoin")
    val c = r.change
    Box(Modifier.fillMaxWidth().heightIn(min = ROW_MIN)) {
        Box(
            Modifier.matchParentSize().clickable(role = Role.Button, onClick = onQr)
                .clearAndSetSemantics {
                    testTag = BtcAddressTags.row(r.index, c)
                    contentDescription = said
                    role = Role.Button
                    onClick(showQr) { onQr(); true }
                },
        )
        Column(Modifier.align(Alignment.CenterStart).fillMaxWidth().padding(start = RAIL, end = ROW_TEXT_END, top = 4.dp, bottom = 3.dp)) {
            RowLineOne(
                index = { Txt("#${r.index}", ROW_META, colors.ink2, Modifier.testTag(BtcAddressTags.index(r.index, c)).clearAndSetSemantics {}, maxLines = 1) },
                count = {
                    if (countText != null) {
                        Txt(countText, if (r.current) ROW_META.copy(fontWeight = FontWeight.Medium) else ROW_META, if (r.current) currentInk() else colors.ink2, Modifier.testTag(BtcAddressTags.count(r.index, c)).clearAndSetSemantics {}, maxLines = 1)
                    } else if (r.loading) {
                        CountPlaceholder(Modifier.testTag(BtcAddressTags.countLoading(r.index, c)))
                    }
                },
                amount = {
                    if (balanceText != null) {
                        Txt(balanceText, ROW_META, if (r.spent) spentInk() else colors.ink, Modifier.testTag(BtcAddressTags.balance(r.index, c)).clearAndSetSemantics {}, maxLines = 1)
                    } else if (r.loading && balanceSlot) {
                        CountPlaceholder(Modifier.testTag(BtcAddressTags.balanceLoading(r.index, c)))
                    }
                },
            )
            val addressMod = Modifier.fillMaxWidth().testTag(BtcAddressTags.address(r.index, c)).clearAndSetSemantics {}
            if (hits != null) BtcSearchAddress(r.address, hits, addressMod)
            else AddressText(r.short, ROW_ADDRESS, colors.ink, addressMod, maxLines = 1)
        }
        Row(Modifier.align(Alignment.CenterEnd).padding(end = 8.dp)) {
            AddressAction(
                if (copied) Icons.Check else Icons.Copy, if (copied) colors.accentText else colors.ink,
                stringResource(R.string.receive_copy_ending, clip, r.address.takeLast(4)), BtcAddressTags.copy(r.index, c),
                state = if (copied) copiedText else null, onClick = copy,
            )
            AddressAction(Icons.Qr, colors.ink, showQr, BtcAddressTags.qr(r.index, c), onClick = onQr)
        }
    }
}

@Composable
private fun RowLineOne(index: @Composable () -> Unit, count: @Composable () -> Unit, amount: @Composable () -> Unit) {
    Layout(contents = listOf(index, count, amount)) { (i, n, a), cs ->
        val w = cs.maxWidth
        val loose = cs.copy(minWidth = 0, minHeight = 0)
        val ip = i.firstOrNull()?.measure(loose)
        val countX = maxOf((COUNT_RAIL - RAIL).roundToPx(), (ip?.width ?: 0) + 12.dp.roundToPx())
        val np = n.firstOrNull()?.measure(loose.copy(maxWidth = (w - countX).coerceAtLeast(0)))
        val ap = a.firstOrNull()?.measure(loose)
        val lineH = maxOf(ip?.height ?: 0, np?.height ?: 0, if (ap != null) ap.height else 0, 20.dp.roundToPx())
        val countEnd = countX + (np?.width ?: 0)
        val own = ap != null && countEnd + 8.dp.roundToPx() > w - ap.width
        val height = if (own) lineH + maxOf(20.dp.roundToPx(), ap.height) else lineH
        layout(w, height) {
            ip?.place(0, (lineH - ip.height) / 2)
            np?.place(countX, (lineH - np.height) / 2)
            ap?.place(w - ap.width, if (own) lineH else (lineH - ap.height) / 2)
        }
    }
}

@Composable
private fun AddressAction(icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color, label: String, tag: String, state: String? = null, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).testTag(tag).clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                if (state != null) stateDescription = state
                onClick { onClick(); true }
            },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, tint) }
}

@Composable
internal fun BtcAddressesEntry(onOpen: () -> Unit) {
    Spacer(Modifier.height(8.dp))
    Box(Modifier.padding(horizontal = RAIL).fillMaxWidth().height(1.dp).background(colors.line))
    Spacer(Modifier.height(8.dp))
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).testTag(BtcAddressTags.ENTRY).clickable(role = Role.Button, onClick = onOpen)
            .padding(start = app.flickwallet.ui.Shapes.gutter, end = app.flickwallet.ui.Shapes.gutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Icon(Icons.AddressList, currentInk()) }
        Spacer(Modifier.width(12.dp))
        Txt(stringResource(R.string.addresses_btc), T.body, colors.ink, maxLines = 1)
    }
}
