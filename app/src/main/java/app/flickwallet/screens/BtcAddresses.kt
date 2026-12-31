package app.flickwallet.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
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

data class AddressRowUi(val index: Int, val address: String, val count: Int?, val current: Boolean, val balanceSat: Long?) {
    val loading: Boolean get() = count == null && !current

    val short: String get() = shortAddress(address)

    val spent: Boolean get() = balanceSat == 0L
}

object BtcAddressList {
    fun rows(all: List<BtcReceiveAddress>, current: String?, tab: AddressTab): List<AddressRowUi> = receiveRows(all.filterNot { it.change }, current, tab)

    fun changeRows(all: List<BtcReceiveAddress>): List<AddressRowUi> = all.filter { it.change && it.used }.sortedByDescending { it.index }
        .map { AddressRowUi(it.index, it.address, it.txCount, current = false, balanceSat = it.balanceSat) }

    private fun receiveRows(all: List<BtcReceiveAddress>, current: String?, tab: AddressTab): List<AddressRowUi> = when (tab) {
        AddressTab.USED -> all.filter { it.used }.sortedByDescending { it.index }
            .map { AddressRowUi(it.index, it.address, it.txCount, current = false, balanceSat = it.balanceSat) }
        AddressTab.UNUSED -> all.filterNot { it.used }.sortedByDescending { it.index }
            .map { AddressRowUi(it.index, it.address, it.txCount, current = it.address == current, balanceSat = null) }
    }

    fun sats(n: Long): String = String.format(Locale.ROOT, "%,d", n)
}

object BtcAddressTags {
    const val ENTRY = "receive-btc-addresses"
    const val USED = "btc-addresses-used"
    const val NONE = "btc-addresses-none"
    const val UNUSED = "btc-addresses-unused"
    fun row(index: Int) = "btc-address-$index"
    fun copy(index: Int) = "btc-address-copy-$index"
    fun qr(index: Int) = "btc-address-qr-$index"
    fun index(index: Int) = "btc-address-index-$index"
    fun count(index: Int) = "btc-address-count-$index"
    fun countLoading(index: Int) = "btc-address-count-loading-$index"
    fun balanceLoading(index: Int) = "btc-address-balance-loading-$index"
    fun balance(index: Int) = "btc-address-balance-$index"
    fun address(index: Int) = "btc-address-text-$index"
}

internal val RAIL = 21.dp
internal val COUNT_RAIL = 65.dp
private val ROW_MIN = 88.dp

internal val BALANCE_END = 22.5.dp

internal val ADDRESS_LINE1: TextStyle = T.meta.copy(fontSize = 14.sp, lineHeight = 14.sp * 1.35f)

internal val ADDRESS_TEXT: TextStyle = TextStyle(
    fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 16.sp * 1.35f,
).address()

private val SPENT_DARK = Color(0xFF7F8C99)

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
    val entry = list.firstOrNull { it.id == w.id }
    val current = receive?.get(w.id)
    val reads by model.btc.reads.collectAsStateWithLifecycle()
    val all by produceState<List<BtcReceiveAddress>?>(null, entry, tip, current, reads) {
        value = entry?.let { model.btc.receiveAddresses(it) }.orEmpty()
    }
    var tab by rememberSaveable { mutableStateOf(AddressTab.USED) }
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
        BtcAddressesBody(all, current, tab, { tab = it }, query = query, onQuery = { query = it }, onFieldFocus = { fieldFocused = it }) { sheet = it to (it == current) }
    }
    sheet?.let { (a, isCurrent) ->
        chainAddresses(mapOf(ChainKind.BTC to a)).firstOrNull()?.let { c -> ReceiveQrSheet(w.name, c, testnet, rotates = isCurrent) { sheet = null } }
    }
}

@Composable
internal fun BtcAddressesBody(
    all: List<BtcReceiveAddress>?,
    current: String?,
    tab: AddressTab,
    onTab: (AddressTab) -> Unit,
    query: String = "",
    onQuery: (String) -> Unit = {},
    onFieldFocus: (Boolean) -> Unit = {},
    onQr: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        AddressTabs(tab, onTab)
        Spacer(Modifier.height(12.dp))
        BtcAddressSearchField(
            query, onQuery,
            label = stringResource(R.string.addresses_search),
            clearLabel = stringResource(R.string.activity_clear_search),
            modifier = Modifier.padding(horizontal = RAIL).fillMaxWidth().onFocusChanged { onFieldFocus(it.hasFocus) },
        )
        val rows = all?.let { BtcAddressList.rows(it, current, tab) }
        val filtering = BtcAddressSearch.filtering(query)
        val shown = rows?.mapNotNull { r -> BtcAddressSearch.hits(query, r.address)?.let { r to it } }
        val scroll = rememberScrollState()
        LaunchedEffect(query, tab) { scroll.scrollTo(0) }
        val tabWord = stringResource(if (tab == AddressTab.USED) R.string.addresses_used else R.string.addresses_unused)
        val count = shown?.size
        val counted = if (filtering && count != null) {
            stringResource(if (count == 1) R.string.addresses_results_one else R.string.addresses_results_many, tabWord, count)
        } else ""
        Box(Modifier.fillMaxWidth().height(12.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = counted }.testTag(BtcAddressSearchTags.COUNT))
        Column(Modifier.weight(1f).fillMaxWidth().clipToBounds().verticalScroll(scroll)) {
            if (shown?.isEmpty() == true) {
                val word = stringResource(if (filtering) R.string.addresses_no_match else R.string.addresses_none)
                Txt(word, T.meta, colors.ink3, Modifier.padding(start = RAIL, top = 16.dp).testTag(BtcAddressTags.NONE))
            }
            shown.orEmpty().forEachIndexed { i, (r, hits) ->
                if (i > 0) Box(Modifier.padding(horizontal = RAIL).fillMaxWidth().height(1.dp).background(colors.line))
                AddressRow(r, if (filtering) hits else null, balanceSlot = tab == AddressTab.USED) { onQr(r.address) }
            }
            NavBarSpace()
        }
    }
}

@Composable
private fun AddressTabs(tab: AddressTab, onSelect: (AddressTab) -> Unit) {
    val label = stringResource(R.string.addresses_btc)
    Row(
        Modifier.padding(horizontal = RAIL).fillMaxWidth().heightIn(min = 48.dp).clip(CircleShape).background(colors.sunk)
            .padding(3.dp).semantics { contentDescription = label }.selectableGroup(),
    ) {
        for ((t, word, tag) in listOf(
            Triple(AddressTab.USED, stringResource(R.string.addresses_used), BtcAddressTags.USED),
            Triple(AddressTab.UNUSED, stringResource(R.string.addresses_unused), BtcAddressTags.UNUSED),
        )) {
            val on = t == tab
            Box(
                Modifier.weight(1f).heightIn(min = 42.dp).clip(CircleShape).then(if (on) Modifier.background(colors.mutedBg) else Modifier)
                    .testTag(tag).selectable(on, role = Role.Tab) { onSelect(t) },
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
    val said = listOfNotNull(stringResource(R.string.addresses_row_spoken, r.index, r.address.takeLast(4)), countText, balanceText)
        .joinToString(", ")
    val showQr = stringResource(R.string.receive_show_qr, "Bitcoin")
    Box(
        Modifier.fillMaxWidth().heightIn(min = ROW_MIN),
    ) {
        Box(
            Modifier.matchParentSize().clickable(role = Role.Button, onClick = onQr)
                .clearAndSetSemantics {
                    testTag = BtcAddressTags.row(r.index)
                    contentDescription = said
                    role = Role.Button
                    onClick(showQr) { onQr(); true }
                },
        )
        Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 3.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.padding(start = RAIL).widthIn(min = COUNT_RAIL - RAIL)) {
                    Txt("#${r.index}", ADDRESS_LINE1, colors.ink2, Modifier.testTag(BtcAddressTags.index(r.index)).clearAndSetSemantics {}.padding(end = 8.dp), maxLines = 1)
                }
                Box(Modifier.weight(1f)) {
                    if (countText != null) {
                        Txt(countText, if (r.current) ADDRESS_LINE1.copy(fontWeight = FontWeight.Medium) else ADDRESS_LINE1, if (r.current) currentInk() else colors.ink2, Modifier.testTag(BtcAddressTags.count(r.index)).clearAndSetSemantics {}, maxLines = 1)
                    } else if (r.loading) {
                        CountPlaceholder(Modifier.testTag(BtcAddressTags.countLoading(r.index)))
                    }
                }
                if (balanceText != null) {
                    Txt(balanceText, ADDRESS_LINE1, if (r.spent) spentInk() else colors.ink2, Modifier.padding(start = 8.dp, end = BALANCE_END).testTag(BtcAddressTags.balance(r.index)).clearAndSetSemantics {}, maxLines = 1)
                } else if (r.loading && balanceSlot) {
                    CountPlaceholder(Modifier.padding(start = 8.dp, end = BALANCE_END).testTag(BtcAddressTags.balanceLoading(r.index)))
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val addressMod = Modifier.padding(start = RAIL, end = 8.dp).weight(1f).testTag(BtcAddressTags.address(r.index)).clearAndSetSemantics {}
                if (hits != null) BtcSearchAddress(r.address, hits, addressMod)
                else AddressText(r.short, ADDRESS_TEXT, colors.ink, addressMod, maxLines = 1)
                Row(Modifier.padding(end = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AddressAction(
                        if (copied) Icons.Check else Icons.Copy, if (copied) colors.accentText else colors.ink,
                        stringResource(R.string.receive_copy_ending, clip, r.address.takeLast(4)), BtcAddressTags.copy(r.index),
                        state = if (copied) copiedText else null, onClick = copy,
                    )
                    AddressAction(Icons.Qr, colors.ink, showQr, BtcAddressTags.qr(r.index), onClick = onQr)
                }
            }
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
