package app.flickwallet.screens

import app.flickwallet.model.DetailRows

import app.flickwallet.model.UsdText
import app.flickwallet.model.text
import androidx.compose.ui.res.stringResource
import app.flickwallet.R
import app.flickwallet.BuildConfig
import java.math.BigInteger
import android.app.Activity
import android.content.ClipboardManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.testTag
import app.flickwallet.ui.ButtonAction
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.core.ChainKind
import app.flickwallet.data.format.AssetDisplay
import app.flickwallet.data.format.forAsset
import app.flickwallet.data.format.AssetLine
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.send.QuoteResult
import app.flickwallet.data.send.SendRefusal
import app.flickwallet.model.AddressClass
import app.flickwallet.model.AppModel
import app.flickwallet.model.BtcSendFlow
import app.flickwallet.model.RecipientText
import app.flickwallet.model.SendFlow
import app.flickwallet.model.SendPick
import app.flickwallet.model.SendPicker
import app.flickwallet.model.SendRow
import app.flickwallet.model.Scan
import app.flickwallet.model.SendScan
import app.flickwallet.model.SendText
import app.flickwallet.model.TronSendFlow
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.CoinIcon
import app.flickwallet.ui.address
import app.flickwallet.ui.FlickTextField
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Icon
import app.flickwallet.ui.IconButton
import app.flickwallet.ui.Icons
import app.flickwallet.ui.LoadingArc
import app.flickwallet.ui.Note
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.Screen
import app.flickwallet.ui.Section
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.ui.shortAddress
import app.flickwallet.model.speaksAmount
import app.flickwallet.model.spokenAmount

import app.flickwallet.data.price.PricePair
import app.flickwallet.data.price.UsdPrices
import app.flickwallet.fee.FeeAsset
import app.flickwallet.fee.FeeModel
import app.flickwallet.fee.FeePrices
import app.flickwallet.model.OpenSend
import app.flickwallet.model.SolanaSendFlow
import app.flickwallet.ui.FlickColors
object SendTags {
    const val ADDRESS_BOX = "send-address-box"
    const val ASSET_BOX = "send-asset-box"
    const val AMOUNT_GROUP = "send-amount-group"
    const val FEE_LINE = "send-fee-line"
    fun row(a: AssetId) = "send-row-${a.name}"
}

@Composable
internal fun sendLines(model: AppModel, scope: AssetId? = null, chain: ChainKind? = null): List<AssetLine> {
    val home by model.home.collectAsStateWithLifecycle()
    val pref by model.assetSort.collectAsStateWithLifecycle()
    val wallet by model.wallet.collectAsStateWithLifecycle()
    val list by model.walletList.collectAsStateWithLifecycle()
    val sol = model.solanaAddresses.collectAsStateWithLifecycle().value[wallet?.id]
    val tron = model.tronAddresses.collectAsStateWithLifecycle().value[wallet?.id]
    val entry = list.firstOrNull { it.id == wallet?.id }
    val h = home?.takeIf { it.walletId == wallet?.id } ?: return emptyList()
    val hidden = (pref ?: h.pref).hidden
    return h.view.assets.filter { l ->
        l.asset.token !in hidden && (scope == null || l.asset.token == scope) && (chain == null || l.asset.chain == chain) && when (l.asset.chain) {
            ChainKind.BTC -> entry?.btcXpub != null
            ChainKind.SOLANA -> sol != null
            ChainKind.TRON -> tron != null
            ChainKind.ETH, ChainKind.BNB -> true
        }
    }
}

private class ShortForm(private val on: Boolean) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        if (!on) return TransformedText(text, OffsetMapping.Identity)
        val short = shortAddress(text.text)
        val map = object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = offset.coerceAtMost(short.length)
            override fun transformedToOriginal(offset: Int) = offset.coerceAtMost(text.length)
        }
        return TransformedText(AnnotatedString(short), map)
    }

    override fun equals(other: Any?) = other is ShortForm && other.on == on
    override fun hashCode() = on.hashCode()
}

internal fun Modifier.sendBox(focused: Boolean, error: Boolean, c: FlickColors): Modifier {
    val shape = RoundedCornerShape(Shapes.input + 2.dp)
    val rim = when {
        error -> c.danger
        focused -> c.accentText
        else -> c.handle
    }
    return clip(shape).background(c.field).border(if (error || focused) 2.dp else 1.dp, rim, shape)
}

private sealed interface FeeSlot {
    data object None : FeeSlot
    data class Loading(val spoken: String) : FeeSlot
    data class Line(val text: String, val danger: Boolean = false, val second: String? = null, val retry: (() -> Unit)? = null) : FeeSlot
}

private class AmountUi(
    val asset: AssetId,
    val text: String,
    val onText: (String) -> Unit,
    val error: String?,
    val over: String?,
    val overSpoken: String?,
    val usd: String?,
    val maxAction: ButtonAction,
    val fee: FeeSlot,
    val notes: @Composable () -> Unit = {},
    val canReview: Boolean,
    val reviewReason: String?,
    val review: Route,
)

@Composable
fun SendScreen(nav: Nav, model: AppModel, p: SendPicker, activity: Activity, prefillAmount: String? = null) {
    LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos { }
        android.os.Trace.endAsyncSection("tap:send", 0)
    }
    val lines = sendLines(model, p.scope, p.chain ?: p.scanChain)
    val display by model.display.collectAsStateWithLifecycle()
    val list by model.walletList.collectAsStateWithLifecycle()
    val wallet by model.wallet.collectAsStateWithLifecycle()
    val sendNames by model.accountNames.collectAsStateWithLifecycle()
    val rows = lines.map { SendRow(it.asset, it.spendable) }
    SideEffect { p.rows = rows }
    val asset = p.asset
    val form = asset?.let { rememberChainForm(model, p, it, prefillAmount) }
    val scanState = remember { SendScanState() }
    val onScan = rememberScanTap(scanState, activity)
    val formNow by androidx.compose.runtime.rememberUpdatedState(form)
    val applyScan: (Scan.Target) -> Unit = { t ->
        scanState.open = false
        val ui = form?.ui
        if (t.amount != null && t.asset != null && p.asset == t.asset && ui != null && ui.asset == t.asset) {
            when (SendScan.amountStep(t.amount, ui.text)) {
                SendScan.AmountStep.ASK -> scanState.ask = t
                SendScan.AmountStep.FILL -> { p.scanned(t); ui.onText(t.amount) }
                else -> p.scanned(t)
            }
        } else {
            p.scanned(t)
            scanState.pending = t.takeIf { it.amount != null && it.asset != null }
        }
    }
    LaunchedEffect(p.toText) {
        scanState.denied = false
        if (scanState.pending?.address != p.toText) scanState.pending = null
    }
    val pendingScan = scanState.pending
    LaunchedEffect(pendingScan, asset) {
        val t = pendingScan ?: return@LaunchedEffect
        if (asset != t.asset) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        val ui = formNow?.ui?.takeIf { it.asset == t.asset } ?: return@LaunchedEffect
        scanState.pending = null
        when (SendScan.amountStep(t.amount, ui.text)) {
            SendScan.AmountStep.FILL -> ui.onText(t.amount!!)
            SendScan.AmountStep.ASK -> scanState.ask = t
            else -> Unit
        }
    }
    var bookScanTo by remember { mutableStateOf<((String) -> Unit)?>(null) }
    if (scanState.open) {
        ScannerWindow(p, { scanState.open = false; bookScanTo = null }) { t ->
            val toBook = bookScanTo
            if (toBook != null) { scanState.open = false; bookScanTo = null; toBook(t.address) } else applyScan(t)
        }
    }
    var bookOpen by remember { mutableStateOf(false) }
    var bookHint by remember { mutableStateOf(false) }
    LaunchedEffect(asset) { if (asset != null && bookHint) { bookHint = false; bookOpen = true } }
    SideEffect { model.addressBook.picked = p.book }
    if (bookOpen && asset != null) {
        AddressBookWindow(
            model, asset.chain, onPick = { e -> bookOpen = false; p.pickBook(e) }, onClose = { bookOpen = false },
            onScan = { fill -> bookScanTo = fill; onScan() },
        )
    }
    scanState.ask?.let { t ->
        UseAmountDialog(t, t.asset!!, onCancel = { scanState.ask = null }) {
            scanState.ask = null
            p.scanned(t)
            formNow?.ui?.takeIf { it.asset == t.asset }?.onText?.invoke(t.amount!!)
        }
    }
    val amountFocus = remember { FocusRequester() }
    var toFocus by remember { mutableStateOf(false) }
    var amtFocus by remember { mutableStateOf(false) }
    val groupView = remember { BringIntoViewRequester() }
    LaunchedEffect(p.focusAmount) { if (p.focusAmount > 0) { runCatching { amountFocus.requestFocus() } } }
    val ime = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(amtFocus, ime) { if (amtFocus) groupView.bringIntoView() }
    val testnet = model.net.testnetRowValue
    LaunchedEffect(Unit) { model.readOnScreenOpen() }
    val amountHad = remember { booleanArrayOf(false) }
    val status = rememberSendStatus(
        model, asset?.chain,
        onRefresh = { form?.reload?.invoke() },
        onSheetClosed = { if (amountHad[0]) runCatching { amountFocus.requestFocus() } },
        read = form?.read,
    )
    val chip = status.chip
    Screen(
        pane = stringResource(R.string.send_title),
        title = stringResource(R.string.send_title),
        gradient = true,
        actions = { if (testnet != null) { TestnetPill(TESTNET_PILL); Spacer(Modifier.width(12.dp)) } },
        chip = status.chipView,
        onBack = {
            model.endSend()
            nav.back()
        },
        bottom = {
            val ui = form?.ui
            val target = ui?.review?.takeIf { ui.canReview && status.unavailable == null }
            val open: (() -> Unit)? = target?.let { route ->
                {
                    if (route == Route.Review) android.os.Trace.beginAsyncSection("tap:review", 0)
                    nav.push(route)
                    if (BuildConfig.DEBUG) android.util.Log.d("FlickReviewTap", "enabled=true callback=REVIEW_PUSHED")
                    Unit
                }
            }
            status.bottom()
            PrimaryButton(
                stringResource(R.string.send_review), open ?: app.flickwallet.ui.NoAction,
                Modifier.fillMaxWidth(), enabled = open != null, disabledReason = ui?.reviewReason, round = true,
                unavailable = status.unavailable, onUnavailable = {
                    status.blocked()
                    if (BuildConfig.DEBUG) android.util.Log.d("FlickReviewTap", "enabled=false callback=UNAVAILABLE_SNACK")
                },
            )
        },
    ) {
        Section {
            if (list.size >= 2) wallet?.let { Txt(sendNames.of(it.id) ?: it.name, T.uiRegular, colors.ink2); Gap(8.dp) }
            val c = p.addr
            val msg = SendPick.message(c, asset, p.fixed != null, rows, p.line, form?.chainError, p.scope)
                ?: form?.extraMessage
            Row(Modifier.fillMaxWidth().heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(stringResource(R.string.label_to), T.uiRegular, colors.ink2)
                Spacer(Modifier.weight(1f))
                val verdict = form?.ownName?.let { stringResource(R.string.send_your_wallet, it) } ?: SendPick.verdict(c, asset)
                if (verdict != null && msg?.error != true && form?.hideVerdict != true && p.book == null) {
                    Icon(Icons.Check, colors.accentText, 18.dp)
                    Spacer(Modifier.width(6.dp))
                    Txt(verdict, T.meta, colors.accentText, maxLines = 1)
                }
            }
            Gap(8.dp)
            val picked = p.book
            if (picked != null) BookPickedCard(picked, onChange = { bookOpen = true }, onClear = { p.setTo("") })
            else AddressBox(p, asset, msg?.takeIf { it.error }?.text, toFocus, { toFocus = it; if (it) amountHad[0] = false }, activity, onScan) {
                if (asset == null) bookHint = true else bookOpen = true
            }
            p.bookCleared?.let { b ->
                ErrorLine(stringResource(R.string.book_network_changed, b.name, DetailRows.network(b.chain, b.network), asset?.let { DetailRows.network(it.chain, p.network) } ?: ""), colors.warn)
            }
            if (bookHint && asset == null) { Gap(8.dp); Txt(stringResource(R.string.book_choose_asset_first), T.uiRegular, colors.ink2) }
            if (p.trimmed) { Gap(8.dp); Txt(RecipientText.TRIMMED, T.uiRegular, colors.ink2) }
            ScanDeniedLine(scanState, activity)
            msg?.let {
                if (it.error) ErrorLine(it.text)
                else { Gap(8.dp); Txt(it.text, T.uiRegular, colors.ink2) }
            }
            if (msg?.error != true) form?.warns?.forEach { ErrorLine(it, colors.warn) }
        }
        if (asset == null) {
            Gap(8.dp)
            AssetList(lines, rows, p, display, when { p.scope != null -> RowFace.NETWORK; p.chain != null -> RowFace.SYMBOL; else -> RowFace.ASSET })
        } else {
            Section {
                Gap(12.dp)
                val line = lines.firstOrNull { it.asset == asset }
                ChosenAsset(asset, line, display.forAsset(asset), p.canChange(rows)) { p.reopen() }
            }
            form?.ui?.let { ui ->
                Section {
                    Column(Modifier.fillMaxWidth().bringIntoViewRequester(groupView).testTag(SendTags.AMOUNT_GROUP)) {
                        Gap(20.dp)
                        Txt(stringResource(R.string.label_amount), T.uiRegular, colors.ink2)
                        Gap(8.dp)
                        AmountGroup(ui, amountFocus, amtFocus, hideFee = chip != null) { amtFocus = it; if (it) amountHad[0] = true }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddressBox(p: SendPicker, asset: AssetId?, errorText: String?, focused: Boolean, onFocus: (Boolean) -> Unit, activity: Activity, onScan: () -> Unit, onBook: () -> Unit) {
    val valid = p.addr is AddressClass.Valid
    val error = errorText != null
    val recipientLabel = stringResource(R.string.send_recipient)
    Column(Modifier.fillMaxWidth().sendBox(focused, error, colors).testTag(SendTags.ADDRESS_BOX)) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            val abbreviated = valid && !focused
            val base = T.body.address().copy(color = colors.ink, textDirection = androidx.compose.ui.text.style.TextDirection.Ltr)
            val style = if (!abbreviated) base else {
                val measurer = androidx.compose.ui.text.rememberTextMeasurer()
                val width = constraints.maxWidth - with(LocalDensity.current) { 2.dp.roundToPx() }
                remember(p.toText, base, width, measurer) {
                    val short = shortAddress(p.toText)
                    var fit = base
                    while (fit.fontSize.value > 1f && measurer.measure(short, fit, softWrap = false).size.width > width) {
                        fit = fit.copy(fontSize = (fit.fontSize.value - 0.5f).sp)
                    }
                    fit
                }
            }
            if (p.toText.isEmpty()) Txt(SendPick.placeholder(asset, p.chain), T.body, colors.ink3, maxLines = if ((asset?.chain ?: p.chain) == ChainKind.BNB) 2 else 1)
            FlickTextField(
                p.toText, { p.setTo(it) },
                Modifier.fillMaxWidth().heightIn(min = 48.dp).onFocusChanged { onFocus(it.isFocused) }.semantics {
                    contentDescription = recipientLabel
                    if (errorText != null) error(errorText)
                },
                textStyle = style,
                singleLine = true,
                visualTransformation = ShortForm(abbreviated),
                decorationBox = { inner -> Box(contentAlignment = Alignment.CenterStart) { inner() } },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
            )
        }
        if (p.toText.isEmpty()) {
            Spacer(Modifier.width(8.dp))
            PastePill {
                val text = activity.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(activity)?.toString() ?: ""
                p.paste(text)
            }
        } else {
            Spacer(Modifier.width(8.dp))
            IconButton(Icons.Close, stringResource(R.string.send_clear_recipient), { p.setTo("") })
        }
        Spacer(Modifier.width(8.dp))
        ScanButton(onScan)
    }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).height(1.dp).background(colors.handle))
    BookEntryRow(onBook)
    }
}

@Composable
internal fun EndLink(text: String, action: ButtonAction) {
    Box(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
            .clickable(enabled = action.enabled, role = Role.Button, onClick = action.click)
            .semantics { (action as? ButtonAction.Disabled)?.reason?.let { stateDescription = it } },
        contentAlignment = Alignment.CenterEnd,
    ) { Txt(text, T.ui.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), if (action.enabled) colors.accentText else colors.ink3) }
}

@Composable
internal fun PastePill(onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(Shapes.pill)).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(Shapes.pill)).background(colors.mutedBg).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Paste, colors.accentText, 16.dp)
            Spacer(Modifier.width(6.dp))
            Txt(stringResource(R.string.action_paste), T.ui.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), colors.ink)
        }
    }
}

@Composable
private fun AssetList(lines: List<AssetLine>, rows: List<SendRow>, p: SendPicker, display: Map<AssetId, AssetDisplay>, face: RowFace) {
    val kind = (p.addr as? AddressClass.Valid)?.kind
    val shown = SendPick.shown(rows, p.listKind).map { it.asset }.toSet()
    Column(Modifier.fillMaxWidth()) {
        lines.forEach { l ->
            androidx.compose.runtime.key(l.asset) {
                AnimatedVisibility(
                    visible = l.asset in shown,
                    enter = fadeIn(tween(120, easing = EaseOut)) + expandVertically(tween(180, easing = EaseOut)),
                    exit = fadeOut(tween(120, easing = EaseOut)) + shrinkVertically(tween(180, easing = EaseOut)),
                ) {
                    val row = rows.first { it.asset == l.asset }
                    Box(Modifier.testTag(SendTags.row(l.asset))) {
                        AssetRow(l, display.forAsset(l.asset), face, enabled = SendPick.selectable(row, kind, rows)) { p.choose(l.asset) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChosenAsset(asset: AssetId, line: AssetLine?, display: AssetDisplay, chevron: Boolean, onTap: () -> Unit) {
    val name = line?.name ?: HomeFormat.name(asset)
    val v = line?.let { display.value(it) }
    val changeLabel = stringResource(R.string.send_change_asset)
    Row(
        Modifier.testTag(SendTags.ASSET_BOX).fillMaxWidth().heightIn(min = 56.dp).sendBox(false, false, colors)
            .then(if (chevron) Modifier.clickable(role = Role.Button, onClickLabel = changeLabel, onClick = onTap) else Modifier)
            .clearAndSetSemantics {
                contentDescription = buildString {
                    append(HomeFormat.fullName(asset, app.flickwallet.model.AppFormatWords.current))
                    v?.let { append(", ").append(spokenValue(it)) }
                }
                if (chevron) role = Role.Button
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoinIcon(HomeFormat.coin(asset))
        Spacer(Modifier.width(12.dp))
        NameAndValue(
            name,
            name = { AssetName(name, HomeFormat.network(asset)) },
            value = { v?.let { Value(it, androidx.compose.ui.text.style.TextAlign.End, home = true) } },
            modifier = Modifier.weight(1f),
        )
        if (chevron) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.ChevronDown, colors.ink2, 20.dp)
        }
    }
}

@Composable
private fun AmountGroup(ui: AmountUi, focus: FocusRequester, focused: Boolean, hideFee: Boolean = false, onFocus: (Boolean) -> Unit) {
    val bad = ui.error != null || ui.over != null
    val amountLabel = stringResource(R.string.send_amount_in, if (HomeFormat.network(ui.asset) != null) HomeFormat.fullName(ui.asset, app.flickwallet.model.AppFormatWords.current) else ui.asset.symbol)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).sendBox(focused, bad, colors).padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            FlickTextField(
                ui.text, ui.onText,
                Modifier.fillMaxWidth().heightIn(min = 48.dp).widthIn(min = 48.dp).focusRequester(focus).onFocusChanged { onFocus(it.isFocused) }.semantics {
                    contentDescription = amountLabel
                    (ui.error ?: ui.overSpoken)?.let { error(it) }
                },
                textStyle = (if (ui.asset.chain == ChainKind.BNB && ui.text.length > 12) T.body else T.input)
                    .copy(color = colors.ink, textDirection = androidx.compose.ui.text.style.TextDirection.Ltr),
                singleLine = ui.asset.chain != ChainKind.BNB,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                decorationBox = { inner ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (ui.text.isEmpty()) Txt("0", T.input, colors.ink3)
                        inner()
                    }
                },
            )
        }
        Spacer(Modifier.width(8.dp))
        Txt(ui.asset.ticker, T.title, colors.ink2)
    }
    Gap(4.dp)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            when {
                ui.error != null -> ErrorLine(ui.error, top = 0.dp)
                ui.over != null -> ErrorLine(ui.over, spoken = ui.overSpoken, top = 0.dp)
                ui.usd != null -> Txt(ui.usd, T.uiRegular, colors.ink2, Modifier.speaksAmount(ui.usd))
            }
        }
        EndLink(stringResource(R.string.send_max), ui.maxAction)
    }
    Box(Modifier.testTag(SendTags.FEE_LINE).fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
        when (val f = if (hideFee) FeeSlot.None else ui.fee) {
            FeeSlot.None -> {}
            is FeeSlot.Loading -> if (ui.asset.chain == ChainKind.BNB) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LoadingArc()
                    Txt(stringResource(R.string.bnb_checking_fee), T.uiRegular, colors.ink2, Modifier.padding(start = 8.dp))
                }
            } else Box(Modifier.semantics { contentDescription = f.spoken }) { LoadingArc() }
            is FeeSlot.Line -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    if (f.danger) ErrorLine(f.text, top = 0.dp) else Column {
                        Txt(f.text, T.uiRegular, colors.ink2, Modifier.speaksAmount(f.text))
                        f.second?.let { line ->
                            Gap(4.dp)
                            Txt(line, T.uiRegular, colors.ink2, Modifier.speaksAmount(line))
                        }
                    }
                }
                f.retry?.let { EndLink(stringResource(R.string.action_try_again), ButtonAction.Ready(it)) }
            }
        }
    }
    ui.notes()
}

private class ChainForm(
    val ui: AmountUi?,
    val chainError: String?,
    val extraMessage: SendPick.Message? = null,
    val warns: List<String> = emptyList(),
    val hideVerdict: Boolean = false,
    val ownName: String? = null,
    val reload: () -> Unit = {},
    val read: OpenSend? = null,
)

@Composable
private fun rememberChainForm(model: AppModel, p: SendPicker, asset: AssetId, prefillAmount: String?): ChainForm? = when (asset.chain) {
    ChainKind.ETH, ChainKind.BNB -> ethForm(model, p, asset, prefillAmount)
    ChainKind.BTC -> btcForm(model, p, prefillAmount)
    ChainKind.SOLANA -> solanaForm(model, p, asset, prefillAmount)
    ChainKind.TRON -> tronForm(model, p, asset, prefillAmount)
}

@Composable
private fun BindAmount(amount: String?, setAmount: (String) -> Unit) {
    var used by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(amount) { if (amount != null && !used) { used = true; setAmount(amount) } }
}

@Composable
private fun ethForm(model: AppModel, p: SendPicker, asset: AssetId, prefill: String?): ChainForm {
    val names by model.accountNames.collectAsStateWithLifecycle()
    val f = remember(asset) { model.ethSendFor(asset) }
    LaunchedEffect(f, p) { if (f.toText != p.toText) f.setTo(p.toText) }
    BindAmount(prefill?.takeIf { f.amountText.isEmpty() }, f::setAmount)
    val token = f.recipientIsTokenContract
    val quote = f.quote
    val reviewReason = when {
        f.recipient == null || token != null || f.amount == null || f.overBalance -> null
        quote is QuoteResult.FeeOverLimit -> SendText.FEE_OVER_LIMIT
        quote is QuoteResult.WouldFail && quote.refusal is SendRefusal.NotOnNetwork -> quote.refusal.text()
        quote is QuoteResult.WouldFail -> stringResource(R.string.send_would_fail)
        else -> null
    }
    val o = f.option
    val feeSuppressed = o != null && f.noEthForFee && !f.showsNoEthForFee
    val fee: FeeSlot = when {
        f.recipient == null || feeSuppressed -> FeeSlot.None
        reviewReason != null -> FeeSlot.Line(reviewReason)
        o != null && !f.showsNoEthForFee -> FeeSlot.Line(f.feeLine(o))
        o == null && f.quoting -> FeeSlot.Loading(stringResource(R.string.send_getting_fee))
        else -> FeeSlot.None
    }
    val own = f.ownWallet
    val extra = if (p.address != null && token != null) SendPick.Message(stringResource(R.string.send_token_contract, token.symbol), true) else null
    val warns = if (p.address == null || token != null) emptyList() else listOfNotNull(
        SendText.SELF_SEND.takeIf { f.isOwnAddress },
        stringResource(R.string.send_contract_check, f.asset.symbol).takeIf { f.okQuote?.recipientIsContract == true },
    )
    val ui = AmountUi(
        asset = f.asset,
        text = f.amountText, onText = f::setAmount,
        error = when (val parsed = f.parsed) {
            is Money.Parsed.Invalid -> INVALID_AMOUNT
            is Money.Parsed.TooPrecise -> stringResource(R.string.send_max_decimals, parsed.maxDigits)
            else -> null
        },
        over = if (f.overBalance) stringResource(R.string.send_not_enough, f.asset.symbol) else null,
        overSpoken = if (f.overBalance) stringResource(R.string.send_not_enough, f.asset.symbol) else null,
        usd = f.amount?.let { a -> f.usd(a, f.asset)?.let { UsdText.usd(it) } },
        maxAction = f.maxAction,
        fee = fee,
        notes = {
            if (o != null && f.recipient != null && f.showsNoEthForFee) {
                Gap(8.dp)
                val maxUsd = f.usd(o.maxCost, f.native)
                Note(
                    SendText.noEthForFee(o.maxCost, f.ethSpendable, feeUsd = maxUsd, native = f.native), colors.dangerSoft, colors.danger, Icons.Alert,
                    spoken = SendText.noEthForFee(o.maxCost, f.ethSpendable, ::spokenAmount, maxUsd, f.native),
                )
            }
        },
        canReview = f.canReview && p.address != null,
        reviewReason = reviewReason,
        review = Route.Review,
    )
    return ChainForm(
        ui, chainError = f.recipientError, extraMessage = extra,
        warns = warns, hideVerdict = p.address != null && f.isOwnAddress,
        ownName = own?.let(names::of)?.takeIf { p.address != null && !f.isOwnAddress },
        reload = { f.requote() },
        read = f,
    )
}

@Composable
private fun btcForm(model: AppModel, p: SendPicker, prefill: String?): ChainForm? {
    val names by model.accountNames.collectAsStateWithLifecycle()
    val btcKey = model.walletList.collectAsStateWithLifecycle().value.firstOrNull { it.id == p.walletId }?.btcXpub
    val f = remember(btcKey) { model.chainSendFor(AssetId.BTC) as? BtcSendFlow } ?: return null
    LaunchedEffect(f, p) { if (f.toText != p.toText) f.setTo(p.toText) }
    BindAmount(prefill?.takeIf { f.amountText.isEmpty() }, f::setAmount)
    val link = p.linkAmount
    LaunchedEffect(link) { if (link != null) { f.setAmount(link); p.linkAmount = null } }
    val loading = f.loadError == null && f.spendable == null && f.recipient != null
    val reviewReason = when {
        f.loadError != null -> null
        loading -> stringResource(R.string.send_getting_coins_fees)
        else -> f.planError
    }
    val over = f.spendable != null && f.overBalance
    val ui = AmountUi(
        asset = AssetId.BTC,
        text = f.amountText, onText = f::setAmount,
        error = when (f.parsed) {
            is Money.Parsed.Invalid -> INVALID_AMOUNT
            is Money.Parsed.TooPrecise -> stringResource(R.string.send_max_decimals, 8)
            else -> null
        },
        over = if (over) stringResource(R.string.send_not_enough, "BTC") else null,
        overSpoken = if (over) stringResource(R.string.send_not_enough, "BTC") else null,
        usd = f.amount?.let { a -> f.usd(a)?.let { UsdText.usd(it) } },
        maxAction = f.maxAction,
        fee = when {
            loading -> FeeSlot.Loading(stringResource(R.string.send_getting_coins_fees))
            f.loadError != null -> FeeSlot.None
            f.planError != null -> FeeSlot.Line(f.planError!!)
            else -> FeeSlot.None
        },
        canReview = f.canReview && p.address != null,
        reviewReason = reviewReason,
        review = Route.ChainReview,
    )
    return ownChainForm(ui, f.recipientError, p, f.isOwnAddress, f.ownWallet?.let(names::of), read = f) { f.load() }
}

@Composable
private fun tronForm(model: AppModel, p: SendPicker, asset: AssetId, prefill: String?): ChainForm? {
    val names by model.accountNames.collectAsStateWithLifecycle()
    val tronAddress = model.tronAddresses.collectAsStateWithLifecycle().value[p.walletId]
    val f = remember(asset, tronAddress) { model.chainSendFor(asset) as? TronSendFlow } ?: return null
    LaunchedEffect(f, p) { if (f.toText != p.toText) f.setTo(p.toText) }
    BindAmount(prefill?.takeIf { f.amountText.isEmpty() }, f::setAmount)
    val loading = f.loadError == null && f.inputs == null && f.recipient != null
    val toSelf = p.address != null && f.isOwnAddress
    val reviewReason = when {
        toSelf -> stringResource(R.string.send_own_cant_send)
        f.loadError != null -> null
        loading -> stringResource(R.string.send_getting_fees)
        else -> f.planError
    }
    val plan = f.sendPlan()
    val trxPrice by remember { model.prices.observe(PricePair.TRX_USD) }.collectAsStateWithLifecycle(null)
    val trxAnswer = trxPrice?.let { HomeFormat.usableAnswer(it, System.currentTimeMillis()) }
    val saved by model.savedPrices.collectAsStateWithLifecycle()
    val ui = AmountUi(
        asset = f.asset,
        text = f.amountText, onText = f::setAmount,
        error = when (f.parsed) {
            is Money.Parsed.Invalid -> INVALID_AMOUNT
            is Money.Parsed.TooPrecise -> stringResource(R.string.send_max_decimals, 6)
            else -> null
        },
        over = if (f.overBalance) stringResource(R.string.send_not_enough, f.asset.symbol) else null,
        overSpoken = if (f.overBalance) stringResource(R.string.send_not_enough, f.asset.symbol) else null,
        usd = if (model.net.showUsd) f.amount?.let { a -> UsdPrices.forSend(saved?.prices, f.asset, PricePair.TRX_USD, trxAnswer)?.let { Money.usdValue(a, f.asset, it) }?.let { UsdText.usd(it) } } else null,
        maxAction = f.maxAction,
        fee = when {
            loading -> FeeSlot.Loading(stringResource(R.string.send_getting_fees))
            toSelf -> FeeSlot.None
            f.loadError != null -> FeeSlot.None
            f.planError != null -> FeeSlot.Line(f.planError!!)
            plan != null -> TronFeeText.keeps(plan, TronFeeText.usd(plan.worstSun, trxAnswer, model.net.showUsd))?.let { FeeSlot.Line(it) } ?: FeeSlot.None
            else -> FeeSlot.None
        },
        notes = { plan?.let { TronFeeText.newAccount(it, TronFeeText.usd(it.activationSun, trxAnswer, model.net.showUsd)) }?.let { Gap(12.dp); Note(it, colors.warnSoft, colors.warn, Icons.Alert) } },
        canReview = f.canReview && p.address != null,
        reviewReason = reviewReason,
        review = Route.ChainReview,
    )
    return ChainForm(
        ui, chainError = f.recipientError,
        extraMessage = SendPick.Message(stringResource(R.string.send_own_cant_send), error = true).takeIf { toSelf },
        hideVerdict = toSelf,
        ownName = f.ownWallet?.let(names::of)?.takeIf { p.address != null && !f.isOwnAddress },
        reload = { f.load() },
        read = f,
    )
}

private fun ownChainForm(
    ui: AmountUi, chainError: String?, p: SendPicker, isOwn: Boolean, ownName: String?,
    read: OpenSend? = null, reload: () -> Unit = {},
): ChainForm = ChainForm(
    ui, chainError = chainError,
    warns = listOfNotNull(SendText.SELF_SEND.takeIf { p.address != null && isOwn }),
    hideVerdict = p.address != null && isOwn,
    ownName = ownName?.takeIf { p.address != null && !isOwn },
    reload = reload,
    read = read,
)

@Composable
private fun solanaForm(model: AppModel, p: SendPicker, asset: AssetId, prefill: String?): ChainForm? {
    val names by model.accountNames.collectAsStateWithLifecycle()
    val address = model.solanaAddresses.collectAsStateWithLifecycle().value[p.walletId]
    val f = remember(p, asset, address) { model.chainSendFor(asset) as? SolanaSendFlow } ?: return null
    SideEffect { f.prefill(prefill) }
    LaunchedEffect(f, p) { if (f.toText != p.toText) f.setTo(p.toText) }
    val usd by model.amountUsd.collectAsStateWithLifecycle()
    val plan = f.sendPlan()
    val own = p.address != null && f.isOwnAddress
    val error = if (own) stringResource(R.string.send_own_cant_send) else f.planError?.takeUnless { f.unreachable }
    val over = if (asset != AssetId.SOL && f.overBalance) stringResource(R.string.send_not_enough, asset.symbol) else null
    fun cost(units: BigInteger) = FeeModel.display(units,
        FeeAsset.SOL, FeePrices { usd.prices.answer(it.pair) }, true).text
    val setup = f.setupCost?.let { stringResource(R.string.send_account_setup_cost, cost(it)) }
    val ui = AmountUi(
        asset, f.amountText, f::setAmount,
        error = when (f.parsed) {
            is Money.Parsed.Invalid -> INVALID_AMOUNT
            is Money.Parsed.TooPrecise -> stringResource(R.string.send_max_decimals, asset.decimals)
            else -> null
        },
        over = over, overSpoken = over,
        usd = f.amount?.let { usd.usdValue(it, asset)?.let(UsdText::usd) },
        maxAction = f.maxAction,
        fee = when {
            f.loading -> FeeSlot.Loading(stringResource(R.string.send_getting_fees))
            own || f.unreachable -> FeeSlot.None
            error != null -> FeeSlot.Line(error, second = setup, retry = f.retry)
            plan != null -> FeeSlot.Line(stringResource(R.string.fee_about, cost(plan.fee)), second = setup)
            else -> FeeSlot.None
        },
        canReview = f.canReview && p.address != null, reviewReason = error, review = Route.ChainReview,
    )
    return ChainForm(ui, chainError = f.recipientError, extraMessage = error?.takeIf { own }?.let { SendPick.Message(it, true) },
        hideVerdict = own, ownName = f.ownWallet?.let(names::of)?.takeUnless { own },
        reload = f::reload, read = f)
}
