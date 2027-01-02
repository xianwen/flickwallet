package app.flickwallet.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.border
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode

enum class Dir {
    IN, OUT, PENDING, FAILED,
    ENDED,
}

const val USDT_TRON = "USDT@TRON"

private val MARKS: Map<String, Pair<Int, Int?>> = mapOf(
    "BNB" to (R.drawable.coin_bnb to null),
    "Binance-Peg USDT" to (R.drawable.coin_usdt to R.drawable.coin_bnb),
    "Binance-Peg USDC" to (R.drawable.coin_usdc to R.drawable.coin_bnb),
    "ETH" to (R.drawable.coin_eth to null),
    "BTC" to (R.drawable.coin_btc to null),
    "SOL" to (R.drawable.coin_sol to null),
    "TRX" to (R.drawable.coin_trx to null),
    "USDC" to (R.drawable.coin_usdc to null),
    "USDT" to (R.drawable.coin_usdt to null),
    "USDC@ETH" to (R.drawable.coin_usdc to R.drawable.net_eth),
    "USDT@ETH" to (R.drawable.coin_usdt to R.drawable.net_eth),
    USDT_TRON to (R.drawable.coin_usdt to R.drawable.net_tron),
    "USDC@SOLANA" to (R.drawable.coin_usdc to R.drawable.coin_sol),
    "USDT@SOLANA" to (R.drawable.coin_usdt to R.drawable.coin_sol),
)

object CoinBadge {
    const val SIDE = 0.4f
    const val RADIUS = 0.125f
    const val RING = 0.0375f
    const val OUT = 0.1f
    const val SOL_BORDER = 0.025f
    const val SOL_INSET = 0.15f
    const val RING_BOX_START = 1f + OUT - SIDE - RING
    const val CENTRE = 1f + OUT - SIDE / 2
}

fun coinReach(symbol: String, size: Dp): Dp = if (networkMark(symbol) != null) size * (CoinBadge.OUT + CoinBadge.RING) else 0.dp

val COIN_KEYS: Set<String> get() = MARKS.keys

fun coinMark(symbol: String): Int = MARKS[symbol]?.first ?: R.drawable.coin_eth

fun networkMark(symbol: String): Int? = MARKS[symbol]?.second

@Composable
fun CoinIcon(symbol: String, dir: Dir? = null, size: Dp = 40.dp, markAlpha: Float = 1f) {
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr,
    ) { CoinIconLtr(symbol, dir, size, markAlpha) }
}

@Composable
private fun CoinIconLtr(symbol: String, dir: Dir?, size: Dp, markAlpha: Float) {
    val c = colors
    val badge = networkMark(symbol)
    val coin = size
    Box(Modifier.size(size).clearAndSetSemantics { }) {
        val markId = coinMark(symbol)
        val cut = Modifier.size(size).graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                if (badge != null) {
                    val at = coin.toPx() * CoinBadge.RING_BOX_START
                    val box = coin.toPx() * (CoinBadge.SIDE + 2 * CoinBadge.RING)
                    val r = coin.toPx() * (CoinBadge.RADIUS + CoinBadge.RING)
                    drawRoundRect(Color.Black, Offset(at, at), Size(box, box), CornerRadius(r, r), blendMode = BlendMode.Clear)
                }
                if (dir != null) {
                    val d = DIR_BOX.toPx()
                    drawCircle(Color.Black, d / 2, Offset(coin.toPx() - d / 2 + DIR_OUT.toPx(), d / 2 - DIR_OUT.toPx()), blendMode = BlendMode.Clear)
                }
            }
        val icon = if (markId == R.drawable.coin_sol) {
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = markAlpha), CircleShape).padding(size * 0.2f)
        } else Modifier.fillMaxSize()
        Box(cut) { Image(painterResource(markId), contentDescription = null, modifier = icon, alpha = markAlpha) }
        badge?.let { mark ->
            val side = size * CoinBadge.SIDE
            val shape = androidx.compose.foundation.shape.RoundedCornerShape(size * CoinBadge.RADIUS)
            val inset = size * (CoinBadge.RING_BOX_START + CoinBadge.RING)
            val m = Modifier.align(Alignment.TopStart).offset(inset, inset).size(side).clip(shape)
            Image(painterResource(mark), contentDescription = null,
                modifier = if (mark == R.drawable.coin_sol) {
                    m.background(Color.Black).border(size * CoinBadge.SOL_BORDER, c.lineStrong, shape).padding(side * CoinBadge.SOL_INSET)
                } else m)
        }
        if (dir != null) {
            val tint = when (dir) {
                Dir.IN -> c.inGreen
                Dir.OUT -> c.ink
                Dir.PENDING -> c.warn
                Dir.FAILED -> c.danger
                Dir.ENDED -> c.ink2
            }
            val icon = when (dir) {
                Dir.IN -> Icons.BadgeIn
                Dir.OUT -> Icons.BadgeOut
                Dir.PENDING -> Icons.BadgeClock
                Dir.FAILED -> Icons.BadgeX
                Dir.ENDED -> Icons.BadgeDash
            }
            Box(
                Modifier.align(Alignment.TopEnd).offset(DIR_OUT, -DIR_OUT).size(DIR_BOX).padding(DIR_RING)
                    .clip(CircleShape).background(c.raised),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, tint, 10.dp) }
        }
    }
}

private val DIR_BOX = 17.5.dp
private val DIR_RING = 1.5.dp
private val DIR_OUT = 2.dp

@Composable
fun RoundAction(label: String, icon: ImageVector, onClick: () -> Unit, primary: Boolean = false, enabled: Boolean = true, disabledReason: String? = null, iconSize: androidx.compose.ui.unit.Dp? = null) {
    val words = LocalUiWords.current
    val c = colors
    val bg = if (primary && enabled) c.accent else c.mutedBg
    val fg = when {
        !enabled -> c.ink2
        primary -> Color.White
        else -> c.ink
    }
    Column(
        Modifier.widthIn(min = 72.dp).heightIn(min = 48.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = ButtonAction.of(enabled, onClick).click)
            .semantics { if (!enabled && disabledReason != null) stateDescription = words.disabled(disabledReason) }
            .padding(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(56.dp).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) { if (iconSize != null) Icon(icon, fg, iconSize) else Icon(icon, fg) }
        Spacer(Modifier.heightIn(min = 4.dp))
        Txt(label, T.ui, if (enabled) c.ink else c.ink2)
    }
}

private const val DASH = "\u2014"

@Composable
fun TxRow(
    symbol: String,
    dir: Dir,
    verb: String,
    who: String,
    amount: String,
    received: Boolean,
    time: String,
    status: String?,
    statusColor: Color,
    verbColor: Color,
    struck: Boolean,
    onClick: () -> Unit,
    ownName: String? = null,
    usd: String? = null,
    spam: Boolean = false,
    whoSaid: String = who,
    second: String? = null,
    secondReceived: Boolean = false,
) {
    val words = LocalUiWords.current
    val c = colors
    val stack = LocalConfiguration.current.fontScale >= 1.5f
    val secondStyle = T.bodyMedium
    val amountColor = when {
        struck -> c.ink2
        received -> c.inGreen
        else -> c.ink
    }
    val said = listOfNotNull(verb, spokenAmount(amount, words), second?.let { spokenAmount(it, words) } ?: usd?.takeIf { it != DASH }?.let { spokenAmount(it, words) }, if (ownName != null) LocalUiWords.current.whoYourWallet(whoSaid, ownName) else if (spam) whoSaid.lowercase() else whoSaid.ifEmpty { null }, time.ifEmpty { null }, status).joinToString(", ")
    val pending = dir == Dir.PENDING
    val verbLine = androidx.compose.ui.text.buildAnnotatedString {
        pushStyle(androidx.compose.ui.text.SpanStyle(color = verbColor)); append(verb); pop()
        if (!pending && time.isNotEmpty()) {
            append(" ")
            pushStyle(androidx.compose.ui.text.SpanStyle(color = c.ink2, fontSize = T.meta.fontSize)); append(time.replace(' ', '\u00A0')); pop()
        }
    }
    val timeLine: @Composable () -> Unit = { if (pending && time.isNotEmpty()) Txt(time.replaceFirstChar { it.uppercase() }, T.meta, c.ink2) }
    val whoLine = @Composable { m: Modifier ->
        if (ownName == null) {
            val color = if (spam) c.warn else c.ink2
            if (stack) Txt(who, T.meta, color, m)
            else AddressText(who, T.meta, color, m, maxLines = 1, softWrap = false)
        } else {
            val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
            Row(m, verticalAlignment = if (stack) Alignment.Top else Alignment.CenterVertically) {
                Icon(Icons.Wallet, c.accentText, 16.dp * scale, if (stack) Modifier.padding(top = 2.dp * scale) else Modifier)
                Spacer(Modifier.width(4.dp))
                Txt(ownName, T.meta.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), c.accentText, maxLines = if (stack) 2 else 1)
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = said
                role = Role.Button
                onClick { onClick(); true }
            }
            .padding(horizontal = if (LocalInCard.current) LocalCardPad.current else Shapes.gutter, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.padding(top = TX_ICON_TOP - 10.dp)) { CoinIcon(symbol, dir) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            val hasWho = who.isNotEmpty() || ownName != null
            val pairStatus = !stack && !hasWho && !pending && status != null && usd != null && second == null
            if (stack) {
                androidx.compose.foundation.text.BasicText(verbLine, style = T.body)
                AmountTxt(amount, T.bodyMedium, amountColor, strike = struck)
                if (second != null) AmountTxt(second, secondStyle, if (secondReceived) c.inGreen else c.ink)
                else if (usd != null) Txt(usd, T.meta, c.ink2)
                if (who.isNotEmpty() || ownName != null) whoLine(Modifier)
                timeLine()
            } else {
                androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val w = constraints.maxWidth
                    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    val scale = LocalConfiguration.current.fontScale
                    val gap = with(density) { 12.dp.roundToPx() }
                    val timeShown = !pending && time.isNotEmpty()
                    val timeAlone = time.replaceFirstChar { it.uppercase() }
                    val p = androidx.compose.runtime.remember(verb, time, timeShown, amount, usd, second, scale, density) {
                        fun one(t: String, style: androidx.compose.ui.text.TextStyle) = measurer.measure(t, style, maxLines = 1, softWrap = false).size.width
                        val v = one(verb, T.body)
                        val withTime = if (!timeShown) v else measurer.measure(
                            androidx.compose.ui.text.buildAnnotatedString {
                                append(verb); append(" ")
                                pushStyle(androidx.compose.ui.text.SpanStyle(fontSize = T.meta.fontSize)); append(time); pop()
                            },
                            T.body, maxLines = 1, softWrap = false,
                        ).size.width
                        RowWidths(v, if (timeShown) one(timeAlone, T.meta) else null, withTime, one(amount, T.bodyMedium), second?.let { one(it, secondStyle) } ?: usd?.let { one(it, T.meta) })
                    }
                    val metaH = androidx.compose.runtime.remember(scale, density) { measurer.measure("0", T.meta, maxLines = 1).size.height }
                    val case = RowLineOne.of(p.verb, p.time, p.verbWithTime, p.amount, w, gap)
                    val beside = case == RowLineOne.TIME_UNDER && RowLineOne.timeBesideDollars(p.time!!, p.usd, w, gap)
                    val timeOnLine1 = timeShown && (case == RowLineOne.FITS || (case == RowLineOne.AMOUNT_UNDER && p.verbWithTime <= w))
                    val alone = status == null && !(pending && time.isNotEmpty())
                    val meta = T.meta.copy(color = c.ink2)
                    androidx.compose.ui.layout.Layout(
                        content = {
                            androidx.compose.foundation.text.BasicText(verb, Modifier.layoutId(ROW_VERB), style = T.body.copy(color = verbColor), softWrap = false, maxLines = 1)
                            if (timeShown) {
                                androidx.compose.foundation.text.BasicText(if (timeOnLine1) time else timeAlone, Modifier.layoutId(ROW_TIME), style = meta, softWrap = false, maxLines = 1)
                            }
                            AmountTxt(amount, T.bodyMedium.copy(textAlign = TextAlign.End), amountColor, Modifier.layoutId(ROW_AMOUNT), strike = struck, maxLines = 1)
                            if (second != null) AmountTxt(second, secondStyle.copy(textAlign = TextAlign.End), if (secondReceived) c.inGreen else c.ink, Modifier.layoutId(ROW_USD), maxLines = 1)
                            else if (usd != null) androidx.compose.foundation.text.BasicText(usd, Modifier.layoutId(ROW_USD), style = meta, softWrap = false, maxLines = 1)
                            if (hasWho) whoLine(Modifier.layoutId(ROW_WHO))
                            if (pairStatus && status != null) Txt(status, T.meta, statusColor, Modifier.layoutId(ROW_STATUS))
                        },
                    ) { ms, cs ->
                        val loose = cs.copy(minWidth = 0, minHeight = 0)
                        fun part(id: String) = ms.firstOrNull { it.layoutId == id }
                        val v = part(ROW_VERB)!!.measure(loose)
                        val t = part(ROW_TIME)?.measure(loose)
                        val a = part(ROW_AMOUNT)!!.measure(loose)
                        val d = part(ROW_USD)?.measure(loose)
                        val whoMax = if (beside || d == null) w else (w - d.width - gap).coerceAtLeast(0)
                        val wh = part(ROW_WHO)?.measure(loose.copy(maxWidth = whoMax))
                        val places = ArrayList<Triple<androidx.compose.ui.layout.Placeable, Int, Int>>()
                        var y = 0
                        fun metaLine(left: androidx.compose.ui.layout.Placeable?, right: androidx.compose.ui.layout.Placeable?) {
                            if (left == null && right == null) return
                            val h = maxOf(metaH, left?.height ?: 0, right?.height ?: 0)
                            left?.let { places += Triple(it, 0, y + (h - it.height) / 2) }
                            right?.let { places += Triple(it, w - it.width, y + (h - it.height) / 2) }
                            y += h
                        }
                        places += Triple(v, 0, 0)
                        var h1 = v.height
                        if (t != null && timeOnLine1) {
                            val dy = v[androidx.compose.ui.layout.FirstBaseline] - t[androidx.compose.ui.layout.FirstBaseline]
                            places += Triple(t, p.verbWithTime - t.width, dy)
                        }
                        if (case != RowLineOne.AMOUNT_UNDER) {
                            places += Triple(a, w - a.width, 0)
                            h1 = maxOf(h1, a.height)
                        }
                        y = h1
                        val state = part(ROW_STATUS)?.measure(loose)
                        val inline = state != null && case == RowLineOne.FITS && state.width <= whoMax
                        when (case) {
                            RowLineOne.FITS -> metaLine(if (inline) state else wh, d)
                            RowLineOne.TIME_UNDER -> if (beside) {
                                metaLine(t, d)
                                if (wh != null) metaLine(wh, null)
                            } else {
                                metaLine(t, null)
                                metaLine(wh, d)
                            }
                            RowLineOne.AMOUNT_UNDER -> {
                                if (t != null && !timeOnLine1) metaLine(t, null)
                                places += Triple(a, w - a.width, y + (metaH - a.height) / 2)
                                y += metaH
                                metaLine(wh, d)
                            }
                        }
                        if (state != null && !inline) metaLine(state, null)
                        val lift = if (alone && y == h1) ((TX_ICON_TOP + 20.dp - 10.dp).roundToPx() - h1 / 2).coerceAtLeast(0) else 0
                        layout(w, y + lift) { places.forEach { (pl, x, py) -> pl.place(x, py + lift) } }
                    }
                }
                timeLine()
            }
            if (status != null && !pairStatus) Txt(status, T.meta, statusColor)
        }
    }
}

private class RowWidths(val verb: Int, val time: Int?, val verbWithTime: Int, val amount: Int, val usd: Int?)

private const val ROW_VERB = "verb"
private const val ROW_TIME = "time"
private const val ROW_AMOUNT = "amount"
private const val ROW_USD = "usd"
private const val ROW_WHO = "who"
private const val ROW_STATUS = "status"

val TX_ICON_TOP = 12.dp

@Composable
fun RowDivider() {
    val inCard = LocalInCard.current
    Box(Modifier.fillMaxWidth().padding(start = if (inCard) 64.dp else 72.dp, end = if (inCard) Shapes.cardPad else Shapes.gutter).heightIn(min = 1.dp, max = 1.dp).background(colors.line))
}

@Composable
fun SheetHandle() = Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
    Box(Modifier.width(36.dp).heightIn(min = 4.dp, max = 4.dp).clip(CircleShape).background(colors.handle))
}

@Composable
fun ListSheet(modifier: Modifier = Modifier, tag: String? = null, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) =
    androidx.compose.runtime.CompositionLocalProvider(LocalInCard provides true) {
        Column(
            modifier.fillMaxWidth().padding(horizontal = Shapes.cardInset).then(if (tag != null) Modifier.testTag(tag) else Modifier)
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(Shapes.card)).background(colors.sunk).padding(bottom = 8.dp),
        ) {
            Spacer(Modifier.heightIn(min = 8.dp))
            content()
        }
    }

@Composable
fun DateHeader(text: String, said: String? = null) {
    val side = if (LocalInCard.current) LocalCardPad.current else Shapes.gutter
    val a11y = if (said == null) Modifier.semantics { heading() } else Modifier.clearAndSetSemantics { heading(); contentDescription = said }
    Txt(text, T.group, colors.ink2, Modifier.fillMaxWidth().padding(start = side, end = side, top = 12.dp, bottom = 4.dp).then(a11y))
}


@Composable
fun <T> Segmented(label: String, options: List<T>, selected: T, text: (T) -> String, onSelect: (T) -> Unit) {
    val c = colors
    val stack = LocalConfiguration.current.fontScale >= 1.5f
    @Composable
    fun option(o: T, modifier: Modifier) {
        val on = o == selected
        val shape = androidx.compose.foundation.shape.RoundedCornerShape(Shapes.button)
        Box(
            modifier.heightIn(min = 48.dp).clip(shape).background(if (on) c.accentSoft else c.mutedBg)
                .then(if (on) Modifier.border(2.dp, c.accentText, shape) else Modifier)
                .selectable(on, role = Role.RadioButton) { onSelect(o) }.padding(horizontal = 8.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) { Txt(text(o), T.ui.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), c.ink) }
    }
    if (stack) {
        Column(Modifier.fillMaxWidth().semantics { contentDescription = label }.selectableGroup(), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            options.forEach { option(it, Modifier.fillMaxWidth()) }
        }
    } else {
        Row(Modifier.fillMaxWidth().semantics { contentDescription = label }.selectableGroup(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            options.forEach { option(it, Modifier.weight(1f)) }
        }
    }
}

