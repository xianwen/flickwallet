package app.flickwallet.screens

import androidx.compose.ui.res.stringResource
import app.flickwallet.R
import android.content.Intent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.flickwallet.core.FlickCore
import app.flickwallet.core.QrCode
import app.flickwallet.ui.CoinIcon
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.LightColors
import app.flickwallet.ui.Plex
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.SheetCloseChip
import app.flickwallet.ui.SheetGrip
import app.flickwallet.ui.sheetEdge
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

import app.flickwallet.Clipboard
private val COPY_FILL = Color(0xFF2B3743)
private val COPY_RIM = Color(0x80BED4EE)
private val SHARE_FILL = Color(0xFF232D37)
private val SHARE_RIM = Color(0x47A0B9D7)
internal val MINT = Color(0xFF8AE3C1)
private val QR_INK = Color(0xFF15191E)

internal const val QR_QUIET = 4

internal const val ADDRESS_HEAD = 6
internal const val ADDRESS_TAIL = 5

internal fun addressBright(i: Int, length: Int): Boolean = i < ADDRESS_HEAD || i >= length - ADDRESS_TAIL

internal fun addressLines(address: String, perLine: Int): List<List<Pair<Int, String>>> {
    val groups = address.chunked(4).mapIndexed { i, g -> i * 4 to g }
    if (groups.isEmpty()) return emptyList()
    val lines = (groups.size + perLine - 1) / perLine
    val balanced = (groups.size + lines - 1) / lines
    return groups.chunked(balanced)
}

@Composable
fun ReceiveQrSheet(walletName: String, c: ChainAddress, testnet: String?, onClose: () -> Unit) {
    HeaderSheet(
        label = stringResource(R.string.receive_title, c.name),
        onClose = onClose,
        header = { close -> QrSheetHeader(walletName, c.name, testnet, close) },
    ) {
        var qr by remember { mutableStateOf<QrCode?>(null) }
        LaunchedEffect(c.address) { qr = withContext(Dispatchers.Default) { FlickCore.qr(c.address) } }
        Spacer(Modifier.height(28.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QrCard(qr, c.symbol) }
        Spacer(Modifier.height(24.dp))
        GroupedAddress(c.address, Modifier.padding(horizontal = Shapes.gutter).testTag(ReceiveTags.ADDRESS))
        Spacer(Modifier.height(28.dp))
        SheetActions(c)
    }
}

@Composable
private fun QrSheetHeader(walletName: String, chain: String, testnet: String?, close: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 64.dp, end = 64.dp, top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            val title = buildAnnotatedString {
                pushStyle(SpanStyle(color = colors.ink2, fontWeight = FontWeight.Normal)); append("$walletName / "); pop()
                pushStyle(SpanStyle(color = colors.ink, fontWeight = FontWeight.Medium)); append(chain); pop()
            }
            androidx.compose.foundation.text.BasicText(
                title, Modifier.align(Alignment.CenterVertically).semantics { heading() },
                style = T.body.copy(textAlign = TextAlign.Center),
            )
            if (testnet != null) TestnetPill(testnet, Modifier.align(Alignment.CenterVertically))
        }
        SheetCloseChip(close, Modifier.align(Alignment.TopEnd).padding(end = 8.dp, top = 4.dp))
    }
}

@Composable
private fun QrCard(qr: QrCode?, symbol: String) {
    val qrLabel = stringResource(R.string.receive_qr)
    Box(
        Modifier.size(200.dp).clip(RoundedCornerShape(16.dp)).background(Color.White).testTag(ReceiveTags.QR_CARD)
            .clearAndSetSemantics { contentDescription = qrLabel },
        contentAlignment = Alignment.Center,
    ) {
        if (qr != null) {
            val path = remember(qr) {
                Path().apply {
                    val n = qr.size
                    for (y in 0 until n) for (x in 0 until n) {
                        if (qr.modules[y * n + x].toInt() == 1) addRect(androidx.compose.ui.geometry.Rect(x.toFloat(), y.toFloat(), x + 1f, y + 1f))
                    }
                }
            }
            Canvas(Modifier.size(200.dp)) {
                val mod = size.width / (qr.size + 2 * QR_QUIET)
                val off = mod * QR_QUIET
                withTransform({ translate(off, off); scale(mod, mod, androidx.compose.ui.geometry.Offset.Zero) }) { drawPath(path, QR_INK) }
            }
            Box(Modifier.size(44.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                CoinIcon(symbol, size = 36.dp, ring = Color.White)
            }
        }
    }
}

private val ADDRESS_STYLE = TextStyle(fontFamily = Plex, fontSize = 18.sp, lineHeight = (18 * 1.4).sp, letterSpacing = 0.01.em, fontFeatureSettings = "tnum", textAlign = TextAlign.Center)

@Composable
private fun GroupedAddress(address: String, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val ink = colors.ink
    val muted = colors.ink3
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxWidth().semantics { contentDescription = address.toCharArray().joinToString(" ") }) {
        val max = constraints.maxWidth
        val perLine = remember(max, measurer) {
            val g = measurer.measure("0000  ", ADDRESS_STYLE).size.width
            when { g * 4 <= max -> 4; g * 3 <= max -> 3; else -> 2 }
        }
        val text = remember(address, perLine, ink, muted) {
            buildAnnotatedString {
                addressLines(address, perLine).forEachIndexed { li, line ->
                    if (li > 0) append("\n")
                    line.forEachIndexed { gi, (start, g) ->
                        if (gi > 0) append("  ")
                        g.forEachIndexed { k, ch ->
                            pushStyle(SpanStyle(color = if (addressBright(start + k, address.length)) ink else muted))
                            append(ch)
                            pop()
                        }
                    }
                }
            }
        }
        androidx.compose.foundation.text.BasicText(text, Modifier.fillMaxWidth(), style = ADDRESS_STYLE.copy(color = muted))
    }
}

@Composable
private fun SheetActions(c: ChainAddress) {
    val view = LocalView.current
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    var copies by remember { mutableStateOf(0) }
    val copiedText = stringResource(R.string.receive_copied)
    val copyText = stringResource(R.string.receive_copy_address)
    LaunchedEffect(copies) { if (copies > 0) { delay(COPIED_MS); copied = false } }
    val copy = {
        Clipboard.copyPublic(context, c.clipLabel, c.address)
        copied = true
        copies++
        @Suppress("DEPRECATION")
        if (android.os.Build.VERSION.SDK_INT <= 32) view.announceForAccessibility(copiedText)
    }
    val share = {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, c.address)
        context.startActivity(Intent.createChooser(send, null).addFlags(if (context is android.app.Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    Layout(
        content = {
            SheetButton(
                if (copied) Icons.CheckBold else Icons.CopyBold, if (copied) copiedText else copyText, COPY_FILL, COPY_RIM, MINT,
                ReceiveTags.COPY_ADDRESS, onClick = copy, label = copyText, state = if (copied) copiedText else null,
            )
            SheetButton(Icons.ShareBold, stringResource(R.string.receive_share), SHARE_FILL, SHARE_RIM, colors.ink, ReceiveTags.SHARE, onClick = share)
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = Shapes.gutter),
    ) { ms, cs ->
        val gap = 12.dp.roundToPx()
        val w = cs.maxWidth
        val half = (w - gap) / 2
        val fits = ms.all { it.maxIntrinsicWidth(cs.maxHeight) <= half }
        if (fits) {
            val ps = ms.map { it.measure(cs.copy(minWidth = half, maxWidth = half, minHeight = 0)) }
            val h = ps.maxOf { it.height }
            layout(w, h) { ps[0].place(0, 0); ps[1].place(w - half, 0) }
        } else {
            val ps = ms.map { it.measure(cs.copy(minWidth = w, maxWidth = w, minHeight = 0)) }
            layout(w, ps[0].height + gap + ps[1].height) { ps[0].place(0, 0); ps[1].place(0, ps[0].height + gap) }
        }
    }
}

@Composable
private fun SheetButton(icon: ImageVector, text: String, fill: Color, rim: Color, iconTint: Color, tag: String, onClick: () -> Unit, label: String = text, state: String? = null) {
    val shape = RoundedCornerShape(26.dp)
    Row(
        Modifier.heightIn(min = 52.dp).clip(shape).background(fill).border(0.5.dp, rim, shape).testTag(tag)
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                if (state != null) stateDescription = state
                onClick { onClick(); true }
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, iconTint, 20.dp)
        Spacer(Modifier.width(8.dp))
        Box {
            Txt(label, T.ui.copy(fontWeight = FontWeight.SemiBold), Color.Transparent, maxLines = 1)
            Txt(text, T.ui.copy(fontWeight = FontWeight.SemiBold), colors.ink, Modifier.align(Alignment.Center), maxLines = 1)
        }
    }
}

@Composable
internal fun HeaderSheet(
    label: String,
    onClose: () -> Unit,
    header: @Composable ColumnScope.(close: () -> Unit) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val progress = remember { Animatable(0f) }
    val drop = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    val animated = remember { android.animation.ValueAnimator.areAnimatorsEnabled() }
    val scope = rememberCoroutineScope()
    val ease = remember { CubicBezierEasing(0.2f, 0f, 0f, 1f) }
    LaunchedEffect(Unit) {
        if (animated) progress.animateTo(1f, tween(250, easing = ease))
        else withContext(FullScale) { progress.animateTo(1f, tween(150, easing = LinearEasing)) }
    }
    val close: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch {
                if (animated) progress.animateTo(0f, tween(200, easing = ease))
                else withContext(FullScale) { progress.animateTo(0f, tween(150, easing = LinearEasing)) }
                onClose()
            }
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        val light = colors === LightColors
        androidx.compose.runtime.SideEffect {
            (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.let { w ->
                androidx.core.view.WindowCompat.getInsetsController(w, view).isAppearanceLightNavigationBars = light
                @Suppress("DEPRECATION")
                w.navigationBarColor = android.graphics.Color.TRANSPARENT
                w.isNavigationBarContrastEnforced = false
                w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                w.setWindowAnimations(0)
            }
        }
        val closeAt = with(LocalDensity.current) { 48.dp.toPx() }
        val flingDown = with(LocalDensity.current) { 1200.dp.toPx() }
        val sheetShape = RoundedCornerShape(topStart = Shapes.sheet, topEnd = Shapes.sheet)
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { alpha = progress.value; compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha }
                .background(Color.Black.copy(alpha = 0.45f))
                .pointerInput(Unit) { detectTapGestures { close() } },
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(Modifier.fillMaxSize().statusBarsPadding().padding(top = 72.dp), contentAlignment = Alignment.BottomCenter) {
                Column(
                    Modifier.fillMaxWidth()
                        .graphicsLayer {
                            if (animated) translationY = (1f - progress.value) * size.height + drop.value else { alpha = progress.value; translationY = drop.value }
                        }
                        .clip(sheetShape).background(colors.raised).sheetEdge(colors.line)
                        .pointerInput(Unit) { detectTapGestures { } }
                        .testTag(ReceiveTags.SHEET)
                        .then(
                            if (closing) Modifier.clearAndSetSemantics { }
                            else Modifier.semantics { paneTitle = label; dialog() },
                        ),
                ) {
                    Column(
                        Modifier.fillMaxWidth().draggable(
                            rememberDraggableState { dy -> scope.launch { drop.snapTo((drop.value + dy).coerceAtLeast(0f)) } },
                            Orientation.Vertical,
                            onDragStopped = { v ->
                                if (drop.value > closeAt || (drop.value > 0f && v > flingDown)) close()
                                else drop.animateTo(0f, androidx.compose.animation.core.spring())
                            },
                        ),
                    ) {
                        Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) { SheetGrip() }
                        header(close)
                    }
                    Column(
                        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                            .navigationBarsPadding().padding(bottom = 16.dp),
                        content = content,
                    )
                }
            }
        }
    }
}

private object FullScale : androidx.compose.ui.MotionDurationScale {
    override val scaleFactor: Float get() = 1f
}
