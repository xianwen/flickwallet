package app.flickwallet.screens

import androidx.compose.ui.res.stringResource
import app.flickwallet.R
import app.flickwallet.model.AppText
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import app.flickwallet.model.AppModel
import app.flickwallet.model.WatchChecks
import app.flickwallet.data.store.WatchTarget
import app.flickwallet.nav.Nav
import app.flickwallet.ui.CoinIcon
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.Screen
import app.flickwallet.ui.Section
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.ui.shortAddress

import app.flickwallet.Clipboard
import app.flickwallet.core.ChainKind
import app.flickwallet.core.NetworkOrder
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.model.AssetId
import app.flickwallet.ui.OptionSheet
import app.flickwallet.nav.Route
data class ChainAddress(val chain: ChainKind, val name: String, val symbol: String, val address: String, val forLine: String, val clipLabel: String) {
    val tag: String get() = chain.name.lowercase()
}

private class ReceiveChain(val chain: ChainKind, val name: String, val symbol: String, val forLine: Int, val clipLabel: Int)

private val RECEIVE_CHAINS = listOf(
    ReceiveChain(ChainKind.BTC, "Bitcoin", "BTC", R.string.receive_for_btc, R.string.send_address_btc),
    ReceiveChain(ChainKind.ETH, "Ethereum", "ETH", R.string.receive_for_eth, R.string.send_address_eth),
    ReceiveChain(ChainKind.TRON, "Tron", "TRX", R.string.receive_for_tron, R.string.send_address_tron),
    ReceiveChain(ChainKind.SOLANA, "Solana", "SOL", R.string.receive_for_sol, R.string.send_address_sol),
    ReceiveChain(ChainKind.BNB, ChainKind.BNB_NAME, "BNB", R.string.receive_for_bnb, R.string.send_address_bnb),
)

fun chainAddresses(byChain: Map<ChainKind, String?>): List<ChainAddress> =
    NetworkOrder.sort(RECEIVE_CHAINS) { it.chain }.mapNotNull { c -> byChain[c.chain]?.let { ChainAddress(c.chain, c.name, c.symbol, it, AppText(c.forLine), AppText(c.clipLabel)) } }

@Composable
private fun walletAddresses(model: AppModel, id: Long, eth: String?, watch: WatchTarget? = null): Map<ChainKind, String?> {
    val solana by model.solanaAddresses.collectAsStateWithLifecycle()
    val tron by model.tronAddresses.collectAsStateWithLifecycle()
    val btc by model.btcReceive.collectAsStateWithLifecycle()
    if (watch != null) return mapOf(
        watch.chain to when (watch.chain) {
            ChainKind.BTC -> if (watch.accountKey) btc?.get(id) else watch.value
            ChainKind.ETH -> eth
            ChainKind.TRON -> tron[id]
            ChainKind.SOLANA -> solana[id]
            ChainKind.BNB -> null
        },
    )
    return mapOf(
        ChainKind.ETH to eth,
        ChainKind.BNB to eth.takeIf { model.coreNetwork == app.flickwallet.core.Network.MAINNET },
        ChainKind.BTC to btc?.get(id),
        ChainKind.TRON to tron[id],
        ChainKind.SOLANA to solana[id],
    )
}

object ReceiveTags {
    fun row(chain: String) = "receive-row-$chain"
    fun copy(chain: String) = "receive-copy-$chain"
    fun qr(chain: String) = "receive-qr-$chain"
    const val SHEET = "receive-sheet"
    const val QR_CARD = "receive-qr-card"
    const val ADDRESS = "receive-address"
    const val COPY_ADDRESS = "receive-copy-address"
    const val SHARE = "receive-share"
    const val ROTATES = "receive-rotates"
}

internal const val COPIED_MS = 2_000L

@Composable
fun ReceiveListScreen(nav: Nav, model: AppModel) {
    val wallet by model.wallet.collectAsStateWithLifecycle()
    val list by model.walletList.collectAsStateWithLifecycle()
    val w = wallet ?: return
    val wName = model.shownName(w.id, w.name)
    val testnet = testnetPill(model.net.testnetRowValue)
    val target = list.firstOrNull { it.id == w.id }?.takeIf { it.watch }?.target
    val addressOnly = WatchChecks.addressOnly(target)
    var sheet by remember { mutableStateOf<ChainAddress?>(null) }
    val chains = chainAddresses(walletAddresses(model, w.id, w.address, target))
    Screen(
        pane = stringResource(R.string.receive), title = stringResource(R.string.receive), onBack = { nav.back() }, gradient = true,
        actions = {
            if (target != null) { WatchPill(); Spacer(Modifier.width(if (testnet != null) 8.dp else 12.dp)) }
            if (testnet != null) { TestnetPill(testnet); Spacer(Modifier.width(12.dp)) }
        },
    ) {
        if (list.size >= 2) Section { Txt(wName, T.uiRegular, colors.ink2); Gap(8.dp) }
        chains.forEach { c -> ReceiveRow(c) { sheet = c } }
        if (chains.any { it.chain == ChainKind.BTC } && !addressOnly) BtcAddressesEntry { nav.push(Route.BtcAddresses) }
    }
    sheet?.let { c ->
        ReceiveQrSheet(wName, c, testnet, rotates = c.chain == ChainKind.BTC && !addressOnly, watch = target?.let { watchLine(it, c.chain) }) { sheet = null }
    }
}

internal val TESTNET_PILL: String get() = AppText(R.string.testnet_pill)

internal fun testnetPill(testnetRowValue: String?): String? = testnetRowValue?.let { TESTNET_PILL }

@Composable
internal fun WatchPill(modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(Shapes.pill)).background(colors.mutedBg).padding(horizontal = 10.dp, vertical = 2.dp)) {
        Txt(AppText(R.string.watch_only), T.meta, colors.ink2, maxLines = 1)
    }
}

internal fun watchLine(target: WatchTarget, chain: ChainKind): String = when {
    chain != ChainKind.BTC -> AppText(R.string.watch_only)
    target.accountKey -> AppText(R.string.watch_receive_line, AppText(R.string.receive_btc_rotates))
    else -> AppText(R.string.watch_receive_line, AppText(R.string.watch_this_address_only))
}

@Composable
internal fun TestnetPill(text: String, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(Shapes.pill)).background(colors.warnSoft).padding(horizontal = 10.dp, vertical = 2.dp)) {
        Txt(text, T.meta, colors.warn, maxLines = 1)
    }
}

private val COPIED_WASH = Brush.horizontalGradient(listOf(Color(0x125CC59F), Color(0x085CC59F)))

@Composable
private fun ReceiveRow(c: ChainAddress, coin: String = c.symbol, onQr: () -> Unit) {
    val view = LocalView.current
    var copied by remember { mutableStateOf(false) }
    var copies by remember { mutableIntStateOf(0) }
    LaunchedEffect(copies) { if (copies > 0) { delay(COPIED_MS); copied = false } }
    val copiedText = stringResource(R.string.receive_copied)
    val copySaid = stringResource(R.string.receive_copy_ending, c.clipLabel, c.address.takeLast(4))
    val copy = {
        Clipboard.copyPublic(view.context, c.clipLabel, c.address)
        copied = true
        copies++
        @Suppress("DEPRECATION")
        if (android.os.Build.VERSION.SDK_INT <= 32) view.announceForAccessibility(copiedText)
    }
    val big = LocalConfiguration.current.fontScale >= 1.5f
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).then(if (copied) Modifier.background(COPIED_WASH) else Modifier),
        verticalAlignment = if (big) Alignment.Top else Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = 60.dp).testTag(ReceiveTags.row(c.tag))
                .clickable(role = Role.Button) { copy() }
                .clearAndSetSemantics {
                    contentDescription = copySaid
                    role = Role.Button
                    if (copied) stateDescription = copiedText
                    onClick { copy(); true }
                }
                .padding(start = Shapes.gutter, top = 6.dp, bottom = 6.dp, end = 12.dp),
            verticalAlignment = if (big) Alignment.Top else Alignment.CenterVertically,
        ) {
            CoinIcon(coin)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt(c.name, T.body, colors.ink, Modifier.weight(1f, fill = false))
                    if (copied) {
                        Spacer(Modifier.width(10.dp))
                        Txt(copiedText, T.uiRegular, colors.accentText, maxLines = 1)
                    }
                }
                Txt(shortAddress(c.address).replace("…", "…​"), T.meta, colors.ink2)
            }
        }
        Row(Modifier.padding(end = 8.dp, top = if (big) 6.dp else 0.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RowAction(
                if (copied) Icons.Check else Icons.Copy, if (copied) colors.accentText else colors.ink, stringResource(R.string.receive_copy, c.clipLabel),
                ReceiveTags.copy(c.tag), state = if (copied) copiedText else null, onClick = copy,
            )
            RowAction(Icons.Qr, colors.ink, stringResource(R.string.receive_show_qr, c.name), ReceiveTags.qr(c.tag), onClick = onQr)
        }
    }
}

@Composable
private fun RowAction(icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color, label: String, tag: String, state: String? = null, onClick: () -> Unit) {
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
fun rememberReceiveSheet(nav: Nav, model: AppModel): (assets: List<AssetId>) -> Unit {
    var open by remember { mutableStateOf<ChainAddress?>(null) }
    var token by remember { mutableStateOf<List<AssetId>>(emptyList()) }
    val wallet by model.wallet.collectAsStateWithLifecycle()
    val w = wallet
    val list by model.walletList.collectAsStateWithLifecycle()
    val target = w?.let { a -> list.firstOrNull { it.id == a.id }?.takeIf { it.watch }?.target }
    val chains = if (w != null) chainAddresses(walletAddresses(model, w.id, w.address, target)) else emptyList()
    val names = model.observedNames()
    if (w != null) {
        val testnet = testnetPill(model.net.testnetRowValue)
        token.firstOrNull()?.let { first ->
            OptionSheet(stringResource(R.string.receive_title, first.symbol), onClose = { token = emptyList() }) { close ->
                token.forEach { a ->
                    chains.firstOrNull { it.chain == a.chain }?.let { c ->
                        ReceiveRow(c, HomeFormat.coin(a)) { open = c; close() }
                    }
                }
            }
        }
        open?.let { c ->
            ReceiveQrSheet(names.of(w.id) ?: w.name, c, testnet, rotates = c.chain == ChainKind.BTC && !WatchChecks.addressOnly(target), watch = target?.let { watchLine(it, c.chain) }) { open = null }
        }
    }
    return { assets ->
        when {
            !model.keysMatch(model.activeId) -> nav.push(Route.Receive)
            assets.map { it.chain }.distinct().size > 1 -> token = assets
            else -> open = assets.firstOrNull()?.chain?.let { k -> chains.firstOrNull { it.chain == k } }
        }
    }
}

private val MENU_GAP = 10.dp
private val CARET_W = 18.dp
private val CARET_H = 9.dp
private val MENU_W = 330.dp
private val MENU_R = 12.dp
private val MENU_BORDER = Color(0xFF2F3A45)

internal val PopoverAbove = androidx.compose.ui.semantics.SemanticsPropertyKey<Boolean>("PopoverAbove")

internal data class PopoverPlacement(val x: Int, val y: Int, val above: Boolean, val caretX: Float)

internal fun placePopover(anchor: androidx.compose.ui.unit.IntRect, shapeH: Int, window: androidx.compose.ui.unit.IntSize, popup: androidx.compose.ui.unit.IntSize, gutter: Int, tipGap: Int, bottomInset: Int): PopoverPlacement {
    val shapeTop = anchor.top + (anchor.height - shapeH) / 2
    val shapeBottom = anchor.top + (anchor.height + shapeH) / 2
    val below = shapeBottom + tipGap
    val upTop = shapeTop - tipGap - popup.height
    val foot = window.height - bottomInset
    val above = below + popup.height > foot && shapeTop - tipGap > foot - shapeBottom - tipGap
    val y = if (above) upTop.coerceAtLeast(0) else below
    val cx = anchor.left + anchor.width / 2
    val x = (if (cx > window.width / 2) anchor.right - popup.width else anchor.left)
        .coerceIn(gutter, maxOf(gutter, window.width - gutter - popup.width))
    return PopoverPlacement(x, y, above, (cx - x).toFloat())
}

@Composable
internal fun AddressesPopover(addresses: Map<ChainKind, String?>, shapeH: Int, onClose: () -> Unit) {
    val density = LocalDensity.current
    var caretX by remember { mutableFloatStateOf(-1f) }
    var above by remember { mutableStateOf(false) }
    val navBottom = androidx.compose.foundation.layout.WindowInsets.navigationBars.getBottom(density)
    val provider = remember(shapeH, density, navBottom) {
        object : androidx.compose.ui.window.PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: androidx.compose.ui.unit.IntRect,
                windowSize: androidx.compose.ui.unit.IntSize,
                layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                popupContentSize: androidx.compose.ui.unit.IntSize,
            ): IntOffset {
                val p = placePopover(
                    anchorBounds, shapeH, windowSize, popupContentSize,
                    gutter = with(density) { Shapes.gutter.roundToPx() },
                    tipGap = with(density) { (MENU_GAP - CARET_H).roundToPx() },
                    bottomInset = navBottom,
                )
                caretX = p.caretX
                above = p.above
                return IntOffset(p.x, p.y)
            }
        }
    }
    Popup(
        popupPositionProvider = ScreenOrigin,
        onDismissRequest = onClose,
        properties = PopupProperties(focusable = false, clippingEnabled = false),
    ) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))
                .clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) { onClose() }
                .clearAndSetSemantics {},
        )
    }
    Popup(popupPositionProvider = provider, onDismissRequest = onClose, properties = PopupProperties(focusable = true)) {
        val screenW = windowWidthDp() - Shapes.gutter * 2
        val width = if (LocalConfiguration.current.fontScale >= 1.5f) screenW else minOf(MENU_W, screenW)
        val outline = remember(caretX, above, density) { PopoverShape(caretX, with(density) { CARET_W.toPx() }, with(density) { CARET_H.toPx() }, with(density) { MENU_R.toPx() }, above) }
        Column(
            Modifier.width(width).testTag(WalletTags.MENU)
                .semantics { set(PopoverAbove, above) }
                .alpha(if (caretX < 0f) 0f else 1f)
                .shadow(10.dp, outline, ambientColor = Color.Black, spotColor = Color.Black)
                .background(colors.raised, outline)
                .border(1.dp, MENU_BORDER, outline)
                .padding(top = if (above) 4.dp else CARET_H + 4.dp, bottom = if (above) CARET_H + 4.dp else 4.dp),
        ) {
            chainAddresses(addresses).forEachIndexed { i, c ->
                if (i > 0) Box(Modifier.padding(start = 60.dp, end = 16.dp).fillMaxWidth().heightIn(min = 1.dp, max = 1.dp).background(colors.line))
                CopyRow(c, coin = 32)
            }
        }
    }
}

private object ScreenOrigin : androidx.compose.ui.window.PopupPositionProvider {
    override fun calculatePosition(anchorBounds: androidx.compose.ui.unit.IntRect, windowSize: androidx.compose.ui.unit.IntSize, layoutDirection: androidx.compose.ui.unit.LayoutDirection, popupContentSize: androidx.compose.ui.unit.IntSize) = IntOffset.Zero
}

private class PopoverShape(private val caretX: Float, private val caretW: Float, private val caretH: Float, private val r: Float, private val up: Boolean = false) : androidx.compose.ui.graphics.Shape {
    override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density): androidx.compose.ui.graphics.Outline {
        val w = size.width
        val t = if (up) 0f else caretH
        val b = if (up) size.height - caretH else size.height
        val half = caretW / 2
        val tip = (if (caretX < 0f) w / 2 else caretX).coerceIn(r + half, w - r - half)
        val p = androidx.compose.ui.graphics.Path().apply {
            moveTo(r, t)
            if (!up) {
                lineTo(tip - half, t)
                lineTo(tip, 0f)
                lineTo(tip + half, t)
            }
            lineTo(w - r, t)
            arcTo(androidx.compose.ui.geometry.Rect(w - 2 * r, t, w, t + 2 * r), -90f, 90f, false)
            lineTo(w, b - r)
            arcTo(androidx.compose.ui.geometry.Rect(w - 2 * r, b - 2 * r, w, b), 0f, 90f, false)
            if (up) {
                lineTo(tip + half, b)
                lineTo(tip, size.height)
                lineTo(tip - half, b)
            }
            lineTo(r, b)
            arcTo(androidx.compose.ui.geometry.Rect(0f, b - 2 * r, 2 * r, b), 90f, 90f, false)
            lineTo(0f, t + r)
            arcTo(androidx.compose.ui.geometry.Rect(0f, t, 2 * r, t + 2 * r), 180f, 90f, false)
            close()
        }
        return androidx.compose.ui.graphics.Outline.Generic(p)
    }
}

@Composable
private fun CopyRow(c: ChainAddress, coin: Int) {
    val view = LocalView.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(2_000); copied = false } }
    val copiedText = stringResource(R.string.receive_copied)
    val copySaid = stringResource(R.string.receive_copy_ending, c.clipLabel, c.address.takeLast(4))
    val copy = {
        Clipboard.copyPublic(view.context, c.clipLabel, c.address)
        copied = true
        @Suppress("DEPRECATION")
        if (android.os.Build.VERSION.SDK_INT <= 32) view.announceForAccessibility(copiedText)
    }
    val big = LocalConfiguration.current.fontScale >= 1.5f
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .clickable(role = Role.Button) { copy() }
            .clearAndSetSemantics {
                contentDescription = copySaid
                role = Role.Button
                if (copied) stateDescription = copiedText
                onClick { copy(); true }
            }
            .padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = if (big) Alignment.Top else Alignment.CenterVertically,
    ) {
        Box(if (big) Modifier.padding(top = 4.dp) else Modifier) { CoinIcon(c.symbol, size = coin.dp) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(c.name, T.body)
                if (copied) {
                    Spacer(Modifier.width(10.dp))
                    Txt(copiedText, T.uiRegular, colors.accentText)
                }
            }
            Txt(shortAddress(c.address), T.uiRegular)
        }
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Icon(if (copied) Icons.Check else Icons.Copy, if (copied) colors.accentText else colors.ink)
        }
    }
}
