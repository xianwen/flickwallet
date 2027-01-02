package app.flickwallet.ui

import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
fun Txt(
    text: String,
    style: TextStyle = T.body,
    color: Color = colors.ink,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    strike: Boolean = false,
    speak: Boolean = true,
) {
    val overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis
    val uiWords = LocalUiWords.current
    val speak = if (speak && ("<\u00a0" in text || BTC_GAP.containsMatchIn(text))) Modifier.semantics { contentDescription = spokenAmount(text, uiWords) } else Modifier
    if (strike && text.startsWith("<\u00A0")) {
        val styled = androidx.compose.ui.text.buildAnnotatedString {
            append(text)
            addStyle(androidx.compose.ui.text.SpanStyle(textDecoration = TextDecoration.LineThrough), 2, text.length)
        }
        BasicText(styled, modifier.then(speak), style = style.copy(color = color), maxLines = maxLines, overflow = overflow)
    } else {
        val drawn = style.copy(color = color, textDecoration = if (strike) TextDecoration.LineThrough else null)
        val faced = remember(text) { if (AddressFace.tokens(text).isEmpty()) null else AddressFace.annotate(text) }
        if (faced == null) {
            BasicText(text, modifier.then(speak), style = drawn, maxLines = maxLines, overflow = overflow)
        } else {
            BasicText(faced, modifier.then(speak).heightIn(min = oneLineHeight(drawn)), style = drawn, maxLines = maxLines, overflow = overflow)
        }
    }
}

private val BTC_GAP = Regex("(?<=[0-9])\u00A0(?=[0-9])")

@Composable
fun Heading(text: String, style: TextStyle = T.screen, modifier: Modifier = Modifier) =
    Txt(text, style, modifier = modifier.semantics { heading() })

@Composable
fun Icon(icon: ImageVector, tint: Color = colors.ink, size: Dp = 24.dp, modifier: Modifier = Modifier) =
    Image(icon, contentDescription = null, modifier = modifier.size(size), colorFilter = ColorFilter.tint(tint))

@Composable
fun Modifier.gradientBackground(): Modifier {
    val c = colors
    val end = with(LocalDensity.current) { Shapes.gradientHeight.toPx() }
    val brush = remember(c, end) { androidx.compose.ui.graphics.Brush.verticalGradient(0f to c.bgTop, 1f to c.bgBottom, startY = 0f, endY = end) }
    return background(brush)
}

@Composable
fun Screen(
    pane: String,
    title: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    scroll: Boolean = true,
    onSystemBack: (() -> Unit)? = null,
    gradient: Boolean = false,
    closeIcon: Boolean = false,
    bottomBar: Boolean = false,
    moreHint: Boolean = false,
    listFade: Boolean = false,
    chip: (@Composable () -> Unit)? = null,
    scrollState: androidx.compose.foundation.ScrollState? = null,
    backEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val back = onSystemBack ?: onBack?.let { ButtonAction.of(backEnabled, it).click }
    if (back != null) androidx.activity.compose.BackHandler(enabled = !LocalLeaving.current, onBack = back)
    val c = colors
    Column(
        Modifier.fillMaxSize().then(if (gradient) Modifier.gradientBackground() else Modifier.background(colors.page))
            .statusBarsPadding().imePadding()
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal))
            .semantics { paneTitle = pane },
    ) {
        if (onBack != null || title != null) {
            TopBar(
                back = { if (onBack != null) IconButton(if (closeIcon) Icons.Close else Icons.Back, if (closeIcon) LocalUiWords.current.close else LocalUiWords.current.back, onBack, enabled = backEnabled) },
                title = { if (title != null) Heading(title, T.title, Modifier.padding(start = 4.dp)) },
                actions = { Row(verticalAlignment = Alignment.CenterVertically, content = actions) },
                chip = chip,
            )
            Spacer(Modifier.height(8.dp))
        }
        val scrolled = scrollState ?: rememberScrollState()
        val more by remember { androidx.compose.runtime.derivedStateOf { moreHint && scroll && scrolled.canScrollForward } }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(
                Modifier.fillMaxSize()
                    .then(if (bottom != null) Modifier.consumeWindowInsets(WindowInsets.navigationBars) else Modifier)
                    .then(if (scroll) Modifier.verticalScroll(scrolled) else Modifier),
            ) {
                content()
                if (scroll) NavBarSpace()
            }
            if ((scroll || listFade) && bottom == null) NavBarFade(Modifier.align(Alignment.BottomCenter))
            if (more) {
                val page = colors.page
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(32.dp)
                        .drawBehind { drawRect(androidx.compose.ui.graphics.Brush.verticalGradient(0f to page.copy(alpha = 0f), 1f to page)) },
                )
            }
        }
        if (bottom != null) {
            val bar = if (bottomBar) Modifier.background(colors.sunk).drawWithContent {
                drawContent()
                drawRect(c.line, size = androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx()))
            } else if (more) Modifier.drawWithContent {
                drawContent()
                drawRect(c.line, size = androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx()))
            } else Modifier
            Column(Modifier.fillMaxWidth().then(bar).navigationBarsPadding().padding(horizontal = Shapes.gutter, vertical = if (bottomBar) 10.dp else 16.dp), content = bottom)
        }
    }
}

internal val CHIP_LINE = 32.dp

@Composable
private fun TopBar(back: @Composable () -> Unit, title: @Composable () -> Unit, actions: @Composable () -> Unit, chip: (@Composable () -> Unit)?) {
    androidx.compose.ui.layout.Layout(
        contents = listOf(back, title, actions, chip ?: {}),
        modifier = Modifier.fillMaxWidth(),
    ) { (bs, ts, acts, cs), c ->
        val side = 8.dp.roundToPx()
        val air = 12.dp.roundToPx()
        val chipEnd = 12.dp.roundToPx()
        val minBar = 56.dp.roundToPx()
        val loose = c.copy(minWidth = 0, minHeight = 0)
        val w = c.maxWidth
        val b = bs.firstOrNull()?.measure(loose)
        val a = acts.firstOrNull()?.measure(loose)
        val ch = cs.firstOrNull()?.measure(loose.copy(maxWidth = (w - 2 * side - chipEnd).coerceAtLeast(0)))
        val bw = b?.width ?: 0
        val aw = a?.width ?: 0
        val tMeasurable = ts.firstOrNull()
        val tFull = tMeasurable?.maxIntrinsicWidth(minBar) ?: 0
        val room = w - 2 * side - bw - aw
        val inline = ch != null && tFull + air + ch.width + chipEnd <= room
        val titleMax = (room - if (inline) air + ch!!.width + chipEnd else if (aw > 0) air else 0).coerceAtLeast(0)
        val t = tMeasurable?.measure(loose.copy(maxWidth = titleMax))
        val barH = maxOf(minBar, t?.height ?: 0, b?.height ?: 0, a?.height ?: 0, if (inline) ch!!.height - 16.dp.roundToPx() else 0)
        val lineH = if (ch != null && !inline) maxOf(CHIP_LINE.roundToPx(), (ch.height - 16.dp.roundToPx())) else 0
        layout(w, barH + lineH) {
            val mid = barH / 2
            b?.place(side, mid - b.height / 2)
            t?.place(side + bw, mid - t.height / 2)
            val chipX = (w - side - chipEnd - (ch?.width ?: 0)).coerceAtLeast(side)
            if (inline) {
                ch!!.place(chipX, mid - ch.height / 2)
                a?.place(chipX - aw, mid - a.height / 2)
            } else {
                a?.place(w - side - aw, mid - a.height / 2)
                ch?.place(chipX, barH + lineH / 2 - ch.height / 2)
            }
        }
    }
}

@Composable
internal fun NavBarFade(modifier: Modifier = Modifier) {
    if (WindowInsets.ime.getBottom(LocalDensity.current) > 0) return
    val bar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val page = colors.page
    Box(
        modifier.fillMaxWidth().height(bar).testTag(NAV_BAR_FADE).drawBehind {
            drawRect(androidx.compose.ui.graphics.Brush.verticalGradient(0f to page.copy(alpha = 0f), 0.5f to page.copy(alpha = NAV_FADE_ALPHA), 1f to page.copy(alpha = NAV_FADE_ALPHA)))
        },
    )
}

const val NAV_BAR_FADE = "nav-bar-fade"

private const val NAV_FADE_ALPHA = 0.92f

@Composable
fun NavBarSpace() = Spacer(Modifier.fillMaxWidth().navigationBarsPadding())

@Composable
fun IconButton(icon: ImageVector, label: String, onClick: () -> Unit, tint: Color = colors.ink, enabled: Boolean = true) {
    val action = ButtonAction.of(enabled, onClick)
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(enabled = action.enabled, onClickLabel = label, role = Role.Button, onClick = action.click)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, if (action.enabled) tint else colors.ink3) }
}

@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    disabledReason: String? = null,
    danger: Boolean = false,
    iconSize: Dp = 20.dp,
    round: Boolean = false,
    unavailable: String? = null,
    onUnavailable: (() -> Unit)? = null,
) {
    val words = LocalUiWords.current
    val action = when {
        unavailable != null -> ButtonAction.Disabled(words.unavailable(unavailable), onUnavailable)
        !enabled -> ButtonAction.Disabled(disabledReason?.let { words.disabled(it) })
        else -> ButtonAction.Ready(onClick)
    }
    val bg = when {
        !action.enabled -> colors.sunk
        danger -> colors.dangerSoft
        else -> colors.accent
    }
    val fg = when {
        !action.enabled -> colors.ink3
        danger -> colors.danger
        else -> Color.White
    }
    val rim = if (action.enabled) null else BorderStroke(1.dp, colors.line)
    ButtonBox(text, action, modifier, bg, fg, rim, icon, iconSize = iconSize, round = round)
}

@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    danger: Boolean = false,
    onClickLabel: String? = null,
    iconSize: Dp = 20.dp,
) {
    val action = ButtonAction.of(enabled, onClick)
    val fg = when {
        !action.enabled -> colors.ink3
        danger -> colors.danger
        else -> colors.ink
    }
    ButtonBox(text, action, modifier, if (danger) colors.dangerSoft else colors.mutedBg, fg, null, icon, onClickLabel = onClickLabel, iconSize = iconSize)
}

val NoAction: () -> Unit = {}

@Composable
private fun ButtonBox(
    text: String,
    action: ButtonAction,
    modifier: Modifier,
    bg: Color,
    fg: Color,
    border: BorderStroke?,
    icon: ImageVector?,
    onClickLabel: String? = null,
    iconSize: Dp = 20.dp,
    round: Boolean = false,
) {
    val shape = RoundedCornerShape(if (round) Shapes.pill else Shapes.button)
    val disabled = action as? ButtonAction.Disabled
    val explain = disabled?.explain
    val currentExplain by rememberUpdatedState(explain)
    Row(
        modifier.heightIn(min = 52.dp).clip(shape).background(bg).then(if (border != null) Modifier.border(border, shape) else Modifier)
            .clickable(enabled = action.enabled, onClickLabel = onClickLabel, role = Role.Button, onClick = action.click)
            .then(if (explain != null) Modifier.pointerInput(Unit) { detectTapGestures { currentExplain?.invoke() } } else Modifier)
            .semantics {
                disabled?.reason?.let { stateDescription = it }
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, fg, iconSize)
            Spacer(Modifier.width(8.dp))
        }
        Txt(text, T.ui.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center), fg)
    }
}

@Composable
fun LinkButton(text: String, onClick: () -> Unit, color: Color = colors.accentText, enabled: Boolean = true, modifier: Modifier = Modifier) {
    Box(
        modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = ButtonAction.of(enabled, onClick).click).padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(text, T.ui.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), if (enabled) color else colors.ink3) }
}

@Composable
fun ButtonPair(
    left: String,
    onLeft: () -> Unit,
    right: String,
    onRight: () -> Unit,
    leftIcon: ImageVector? = null,
    rightIcon: ImageVector? = null,
    rightEnabled: Boolean = true,
    rightDisabledReason: String? = null,
    rightDanger: Boolean = false,
    primaryFirst: Boolean = false,
    iconSize: Dp = 20.dp,
    leftEnabled: Boolean = true,
    rightUnavailable: String? = null,
    onRightUnavailable: (() -> Unit)? = null,
) {
    androidx.compose.ui.layout.Layout(
        content = {
            SecondaryButton(left, onLeft, icon = leftIcon, iconSize = iconSize, enabled = leftEnabled)
            PrimaryButton(right, onRight, enabled = rightEnabled, icon = rightIcon, disabledReason = rightDisabledReason, danger = rightDanger, iconSize = iconSize, unavailable = rightUnavailable, onUnavailable = onRightUnavailable)
        },
        modifier = Modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        val gap = 12.dp.roundToPx()
        val width = constraints.maxWidth
        val half = (width - gap) / 2
        val fits = measurables.all { it.maxIntrinsicWidth(constraints.maxHeight) <= half }
        if (fits) {
            val ps = measurables.map { it.measure(constraints.copy(minWidth = half, maxWidth = half)) }
            val h = ps.maxOf { it.height }
            layout(width, h) {
                val (l, r) = if (primaryFirst) ps[1] to ps[0] else ps[0] to ps[1]
                l.place(0, (h - l.height) / 2)
                r.place(width - half, (h - r.height) / 2)
            }
        } else {
            val ps = measurables.map { it.measure(constraints.copy(minWidth = width, maxWidth = width, minHeight = 0)) }
            layout(width, ps[0].height + gap + ps[1].height) {
                ps[1].place(0, 0)
                ps[0].place(0, ps[1].height + gap)
            }
        }
    }
}

val LocalClock = androidx.compose.runtime.staticCompositionLocalOf<() -> Long> { System::currentTimeMillis }

val LocalInCard = androidx.compose.runtime.staticCompositionLocalOf { false }

val LocalCardPad = androidx.compose.runtime.staticCompositionLocalOf { Shapes.cardPad }

@Composable
fun Card(
    modifier: Modifier = Modifier,
    outlined: Boolean = false,
    tag: String? = null,
    rowPad: Dp = Shapes.cardPad,
    content: @Composable () -> Unit,
) {
    val line = colors.line
    val pad = with(LocalDensity.current) { rowPad.toPx() }
    val tops = remember { mutableListOf<Int>() }
    androidx.compose.runtime.CompositionLocalProvider(LocalInCard provides true, LocalCardPad provides rowPad) {
        androidx.compose.ui.layout.Layout(
            content = content,
            modifier = modifier.fillMaxWidth().padding(horizontal = Shapes.cardInset).then(if (tag != null) Modifier.testTag(tag) else Modifier).clip(RoundedCornerShape(Shapes.card)).background(colors.sunk)
                .then(if (outlined) Modifier.border(1.dp, colors.cardOutline, RoundedCornerShape(Shapes.card)) else Modifier)
                .drawWithContent {
                    drawContent()
                    tops.forEach { y -> drawRect(line, androidx.compose.ui.geometry.Offset(pad, y.toFloat()), androidx.compose.ui.geometry.Size(size.width - 2 * pad, 1.dp.toPx())) }
                },
        ) { ms, c ->
            val ps = ms.map { it.measure(c.copy(minHeight = 0)) }
            val h = ps.sumOf { it.height }
            layout(c.maxWidth, h) {
                tops.clear()
                var y = 0
                ps.forEachIndexed { i, p ->
                    if (i > 0 && p.height > 0) tops += y
                    p.place(0, y)
                    y += p.height
                }
            }
        }
    }
}

@Composable
fun GroupHeader(text: String, modifier: Modifier = Modifier) =
    Txt(text, T.group, colors.ink2, modifier.fillMaxWidth().padding(start = Shapes.gutter, end = Shapes.gutter, top = 16.dp, bottom = 8.dp).semantics { heading() })

@Composable
fun Divider(inset: Dp = Shapes.gutter) =
    Box(Modifier.fillMaxWidth().padding(horizontal = inset).height(1.dp).background(colors.line))

@Composable
fun Section(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().padding(horizontal = Shapes.gutter), content = content)

@Composable
fun Gap(h: Dp) = Spacer(Modifier.height(h))

val LocalStackFrom = androidx.compose.runtime.compositionLocalOf { 1.5f }

val LocalLeaving = androidx.compose.runtime.compositionLocalOf { false }

@Composable
fun LabelValue(
    label: String,
    value: String,
    sub: String? = null,
    valueColor: Color = colors.ink,
    valueSuffix: String? = null,
    suffixSpoken: String? = null,
    spoken: String? = null,
    live: Boolean = false,
    fit: Pair<String, String>? = null,
    spokenValue: String? = null,
    centered: Boolean = false,
    splitGap: Dp = 16.dp,
) {
    if (spoken != null || live || valueSuffix != null) return SplitLabelValue(label, value, valueColor, valueSuffix, suffixSpoken, spoken, live, fit, centered, splitGap)
    val valueSays = if (spokenValue != null) Modifier.semantics { contentDescription = spokenValue } else Modifier
    val inCard = LocalInCard.current
    val pad = if (inCard) LocalCardPad.current else Shapes.gutter
    if (androidx.compose.ui.platform.LocalConfiguration.current.fontScale >= LocalStackFrom.current) {
        Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).semantics(mergeDescendants = true) { }.padding(horizontal = pad, vertical = 12.dp)) {
            Txt(label, T.body, colors.ink2)
            Txt(value, T.body, valueColor, valueSays)
            if (sub != null) Txt(sub, T.meta, colors.ink2)
        }
    } else {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).semantics(mergeDescendants = true) { }.padding(horizontal = pad, vertical = 12.dp), verticalAlignment = if (centered) Alignment.CenterVertically else Alignment.Top) {
            if (spokenValue != null) {
                Txt(label, T.body, colors.ink2, Modifier.weight(1f).padding(end = 16.dp))
            } else {
                Txt(label, T.body, colors.ink2, Modifier.padding(end = 16.dp))
                Spacer(Modifier.weight(1f))
            }
            Column(horizontalAlignment = Alignment.End) {
                Txt(value, T.body, valueColor, valueSays)
                if (sub != null) Txt(sub, T.meta, colors.ink2)
            }
        }
    }
    if (!inCard) Divider()
}

@Composable
private fun SplitLabelValue(label: String, value: String, valueColor: Color, suffix: String?, suffixSpoken: String?, spoken: String?, live: Boolean, fit: Pair<String, String>?, centered: Boolean, splitGap: Dp) {
    val inCard = LocalInCard.current
    val pad = if (inCard) LocalCardPad.current else Shapes.gutter
    val nodeA = Modifier.clearAndSetSemantics {
        contentDescription = spoken ?: "$label, $value"
        if (live) liveRegion = LiveRegionMode.Polite
    }
    val hidden = Modifier.clearAndSetSemantics { }
    val nodeB = Modifier.clearAndSetSemantics { contentDescription = suffixSpoken ?: suffix.orEmpty() }
    val measurer = rememberTextMeasurer()
    val style = T.body
    val density = androidx.compose.ui.platform.LocalDensity.current
    val scale = androidx.compose.ui.platform.LocalConfiguration.current.fontScale
    val stackFrom = LocalStackFrom.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = constraints.maxWidth - with(density) { (pad * 2).roundToPx() }
        val (fitLabel, fitValue) = fit ?: (label to listOfNotNull(value, suffix).joinToString(" "))
        val fitValueW = remember(fitValue, style, scale) { measurer.measure(fitValue, style).size.width }
        val fitLabelW = remember(fitLabel, style, scale) { measurer.measure(fitLabel, style).size.width }
        val gap = with(density) { splitGap.roundToPx() }
        val valueNow = remember(value, suffix, style, scale) { measurer.measure(listOfNotNull(value, suffix).joinToString(" "), style).size.width }
        val oneLine = scale < stackFrom && fitLabelW + gap + maxOf(fitValueW, valueNow) <= width
        val partsW = remember(fit, value, suffix, style, scale) {
            if (fit == null) 0 else (fitValue.split(" ", limit = 2) + listOfNotNull(value, suffix)).maxOf { measurer.measure(it, style).size.width }
        }
        val beside = fit != null && !oneLine && scale < stackFrom && fitLabelW + gap + partsW <= width
        val stack = !oneLine && !beside
        val twoLines = stack && fitValueW > width
        val lineH = remember(style, scale) { measurer.measure("A\nA", style).size.height }
        val valueW = remember(value, suffix, style, scale) { measurer.measure(listOfNotNull(value, suffix).joinToString(" "), style).size.width }
        val values = @Composable {
            if (valueW <= width || !stack) {
                Row {
                    Txt(value, style, valueColor, hidden, maxLines = 1)
                    if (suffix != null) Txt(suffix, style, colors.ink2, nodeB.padding(start = 5.dp), maxLines = 1)
                }
            } else {
                Column {
                    Txt(value, style, valueColor, hidden)
                    if (suffix != null) Txt(suffix, style, colors.ink2, nodeB)
                }
            }
        }
        if (beside) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = pad, vertical = 12.dp)) {
                Box(nodeA.weight(1f)) { Txt(label, style, colors.ink2, Modifier.padding(end = splitGap)) }
                Column(Modifier.heightIn(min = with(density) { lineH.toDp() }), horizontalAlignment = Alignment.End) {
                    Txt(value, style, valueColor, hidden, maxLines = 1)
                    if (suffix != null) Txt(suffix, style, colors.ink2, nodeB, maxLines = 1)
                }
            }
        } else if (stack) {
            Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = pad, vertical = 12.dp)) {
                Box(nodeA.fillMaxWidth()) { Txt(label, style, colors.ink2) }
                Box(if (twoLines) Modifier.heightIn(min = with(density) { lineH.toDp() }) else Modifier) { values() }
            }
        } else {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = pad, vertical = 12.dp), verticalAlignment = if (centered) Alignment.CenterVertically else Alignment.Top) {
                Box(nodeA.weight(1f)) { Txt(label, style, colors.ink2, Modifier.padding(end = splitGap)) }
                values()
            }
        }
    }
    if (!inCard) Divider()
}

enum class TileTone { Accent, Warn, Danger }

fun rowTileTag(tone: TileTone, mark: String) = "row-tile:${tone.name}:$mark"

@Composable
fun RowTile(icon: ImageVector, tone: TileTone = TileTone.Accent) =
    RowTileBox(tone, icon.name) { fg -> Icon(icon, fg, 20.dp) }

@Composable
fun RowTile(letter: String, tone: TileTone = TileTone.Accent) {
    val size = with(LocalDensity.current) { 15.dp.toSp() }
    RowTileBox(tone, letter) { fg ->
        BasicText(letter, style = T.group.copy(color = fg, fontSize = size, lineHeight = size, textAlign = androidx.compose.ui.text.style.TextAlign.Center))
    }
}

@Composable
private fun RowTileBox(tone: TileTone, mark: String, content: @Composable (Color) -> Unit) {
    val c = colors
    val (bg, fg) = when (tone) {
        TileTone.Accent -> c.accentSoft to c.accentText
        TileTone.Warn -> c.warnSoft to c.warn
        TileTone.Danger -> c.dangerSoft to c.danger
    }
    Box(
        Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(bg).clearAndSetSemantics { testTag = rowTileTag(tone, mark) },
        contentAlignment = Alignment.Center,
    ) { content(fg) }
}

@Composable
fun NavRow(title: String, value: String? = null, onClick: (() -> Unit)?, titleColor: Color = colors.ink, chevron: Boolean = true, sub: String? = null, valueColor: Color = colors.ink2, leading: (@Composable () -> Unit)? = null, modifier: Modifier = Modifier) {
    val inCard = LocalInCard.current
    val stack = androidx.compose.ui.platform.LocalConfiguration.current.fontScale >= 1.5f
    Row(
        Modifier.fillMaxWidth().then(modifier).heightIn(min = 56.dp)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier.semantics(mergeDescendants = true) { })
            .padding(horizontal = if (inCard) LocalCardPad.current else Shapes.gutter, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Txt(title, T.body, titleColor)
            if (sub != null) Txt(sub, T.meta, colors.ink2)
            if (stack && value != null) Txt(value, T.uiRegular, valueColor)
        }
        if (!stack && value != null) Txt(value, T.uiRegular, valueColor, Modifier.padding(start = 12.dp))
        if (chevron) Icon(Icons.Chevron, colors.ink3, 20.dp, Modifier.padding(start = 8.dp))
    }
    if (!inCard) Box(Modifier.fillMaxWidth().height(1.dp).background(colors.line))
}

@Composable
fun ToggleRow(title: String, on: Boolean, onChange: (Boolean) -> Unit, sub: String? = null, leading: (@Composable () -> Unit)? = null) {
    val inCard = LocalInCard.current
    val state = LocalUiWords.current.let { if (on) it.on else it.off }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(value = on, role = Role.Switch, onValueChange = onChange)
            .semantics { stateDescription = state }
            .padding(horizontal = if (inCard) LocalCardPad.current else Shapes.gutter, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Txt(title, T.body, colors.ink)
            if (sub != null) Txt(sub, T.meta, colors.ink2)
        }
        PillSwitch(on, Modifier.padding(start = 12.dp))
    }
    if (!inCard) Box(Modifier.fillMaxWidth().height(1.dp).background(colors.line))
}

@Composable
fun PillSwitch(on: Boolean, modifier: Modifier = Modifier) {
    val track = RoundedCornerShape(16.dp)
    Box(
        modifier.size(52.dp, 32.dp).clip(track)
            .then(if (on) Modifier.background(colors.accentPress) else Modifier.background(colors.mutedBg).border(1.5.dp, colors.lineStrong, track))
            .clearAndSetSemantics { },
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            Modifier.padding(horizontal = if (on) 4.dp else 6.dp).size(if (on) 24.dp else 20.dp)
                .background(if (on) Color.White else colors.ink2, CircleShape),
        )
    }
}

@Composable
fun <T> RadioGroup(
    label: String,
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    text: (T) -> String,
    trailing: (T) -> String? = { null },
    trailingSub: (T) -> String? = { null },
) {
    val inCard = LocalInCard.current
    val uiWords = LocalUiWords.current
    val rows: @Composable () -> Unit = {
        options.forEachIndexed { i, o ->
            val on = o == selected
            if (inCard && i > 0) Box(Modifier.fillMaxWidth().padding(horizontal = Shapes.cardPad).height(1.dp).background(colors.line))
            val tr = trailing(o)
            val sub = trailingSub(o)
            val says = if (tr == null && sub == null) null else listOfNotNull(text(o), tr?.let { spokenAmount(it, uiWords) }, sub?.let { spokenAmount(it, uiWords) }).joinToString(", ")
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .selectable(selected = on, role = Role.RadioButton, onClick = { onSelect(o) })
                    .then(if (says != null) Modifier.semantics { contentDescription = says } else Modifier)
                    .padding(horizontal = if (inCard) LocalCardPad.current else Shapes.gutter, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioDot(on)
                Spacer(Modifier.width(16.dp))
                Txt(text(o), T.body, modifier = Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.End) {
                    tr?.let { Txt(it, T.body) }
                    sub?.let { Txt(it, T.meta, colors.ink2) }
                }
            }
            if (!inCard) Divider()
        }
    }
    if (inCard) {
        Column(Modifier.fillMaxWidth().semantics { contentDescription = label }.selectableGroup()) { rows() }
    } else {
        Column(Modifier.fillMaxWidth().semantics { contentDescription = label }.selectableGroup()) { rows() }
    }
}

@Composable
fun RadioDot(on: Boolean) {
    Box(
        Modifier.size(24.dp).clip(CircleShape)
            .then(if (on) Modifier.background(colors.accent) else Modifier.border(2.dp, colors.lineStrong, CircleShape)),
        contentAlignment = Alignment.Center,
    ) { if (on) Box(Modifier.size(9.dp).clip(CircleShape).background(Color.White)) }
}

@Composable
fun Pill(text: String, bg: Color, fg: Color) =
    Box(Modifier.clip(RoundedCornerShape(Shapes.pill)).background(bg).padding(horizontal = 12.dp, vertical = 6.dp)) {
        Txt(text, T.ui, fg)
    }

@Composable
fun Snack(text: String, modifier: Modifier = Modifier) =
    Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(colors.snackBg)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) { Txt(text, T.uiRegular, colors.snackInk) }

@Composable
fun Snack(text: String, action: String, onAction: () -> Unit, modifier: Modifier = Modifier, actionLabel: String? = null) =
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(8.dp)).background(colors.snackBg)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(text, T.uiRegular, colors.snackInk, Modifier.weight(1f).padding(vertical = 14.dp).semantics { liveRegion = LiveRegionMode.Polite })
        Box(
            Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button, onClick = onAction)
                .then(if (actionLabel != null) Modifier.semantics { contentDescription = actionLabel } else Modifier)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) { Txt(action, T.ui.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), DarkColors.accentText, speak = actionLabel == null) }
    }

@Composable
fun RowIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = colors.ink2,
    state: String? = null,
    enabled: Boolean = true,
) {
    val action = ButtonAction.of(enabled, onClick)
    Box(
        modifier.size(48.dp).clip(RoundedCornerShape(Shapes.button)).clickable(enabled = action.enabled, role = Role.Button, onClick = action.click)
            .semantics {
                contentDescription = label
                if (state != null) stateDescription = state
            },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, if (action.enabled) tint else colors.ink3, 20.dp) }
}

@Composable
fun LabelBar(
    modifier: Modifier = Modifier,
    minHeight: Dp = 48.dp,
    gap: Dp = 12.dp,
    trailing: (@Composable () -> Unit)? = null,
    label: @Composable () -> Unit,
) {
    androidx.compose.ui.layout.Layout(
        contents = listOf(label, trailing ?: {}),
        modifier = modifier.fillMaxWidth(),
    ) { (labels, trailings), constraints ->
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val l = labels.first().measure(loose)
        val t = trailings.firstOrNull()?.measure(loose)
        val minH = minHeight.roundToPx()
        if (t == null) {
            val h = maxOf(l.height, minH)
            layout(width, h) { l.place(0, (h - l.height) / 2) }
        } else if (l.width + gap.roundToPx() + t.width <= width) {
            val h = maxOf(maxOf(l.height, t.height), minH)
            layout(width, h) {
                l.place(0, (h - l.height) / 2)
                t.place(width - t.width, (h - t.height) / 2)
            }
        } else {
            val h = maxOf(l.height + 4.dp.roundToPx() + t.height, minH)
            layout(width, h) {
                l.place(0, 0)
                t.place(width - t.width, h - t.height)
            }
        }
    }
}

@Composable
fun OwnWalletPill(name: String, modifier: Modifier = Modifier, spoken: String? = LocalUiWords.current.yourWallet(name), outline: Boolean = false) {
    val scale = LocalDensity.current.fontScale
    val shape = RoundedCornerShape(if (outline && LocalConfiguration.current.fontScale >= 1.5f) 12.dp else 16.dp)
    Row(
        modifier.heightIn(min = 32.dp).clip(shape)
            .then(if (outline) Modifier.border(1.5.dp, colors.accentText, shape) else Modifier.background(colors.accentSoft))
            .padding(start = 10.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val text = @Composable {
            Txt(
                name, T.meta.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), colors.accentText,
                if (spoken != null) Modifier.semantics { contentDescription = spoken } else Modifier, maxLines = 2,
            )
        }
        if (outline) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Wallet, colors.accentText, 16.dp * scale, Modifier.padding(top = 2.dp * scale))
                Spacer(Modifier.width(6.dp))
                text()
            }
        } else {
            Icon(Icons.Wallet, colors.accentText, 16.dp)
            Spacer(Modifier.width(6.dp))
            text()
        }
    }
}

@Composable
fun Note(text: String, bg: Color = colors.sunk, fg: Color = colors.ink, icon: ImageVector? = null, modifier: Modifier = Modifier, spoken: String? = null) {
    Row(Modifier.fillMaxWidth().then(modifier).clip(RoundedCornerShape(Shapes.note)).background(bg).padding(horizontal = 14.dp, vertical = 12.dp)) {
        if (icon != null) {
            Icon(icon, fg, 20.dp, Modifier.padding(top = 1.dp))
            Spacer(Modifier.width(10.dp))
        }
        Txt(text, T.ui.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal), fg, if (spoken != null) Modifier.semantics { contentDescription = spoken } else Modifier)
    }
}

@Composable
fun AddressBlock(
    address: String,
    modifier: Modifier = Modifier,
    style: TextStyle = T.titleRegular,
    color: Color = colors.ink,
    highlight: Set<Int> = emptySet(),
    selectable: Boolean = false,
    bright: Boolean = false,
) {
    val face = style.address()
    val groups = remember(address) { AddressGroups.of(address) }
    val muted = colors.ink3
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val danger = colors.danger
    BoxWithConstraints(modifier.fillMaxWidth().semantics { contentDescription = address.toCharArray().joinToString(" ") }) {
        val groupWidth = with(density) { measurer.measure("0000  ", face).size.width.toDp() }
        val perLine = when {
            groupWidth * 4 <= maxWidth -> 4
            groupWidth * 3 <= maxWidth -> 3
            else -> 2
        }
        val lines = groups.size.let { n -> (n + perLine - 1) / perLine }
        val balanced = (groups.size + lines - 1) / lines
        MaybeSelectable(selectable) { Column {
            groups.withIndex().chunked(balanced).forEach { line ->
                val text = androidx.compose.ui.text.buildAnnotatedString {
                    line.forEachIndexed { i, (gi, g) ->
                        if (i > 0) append("  ")
                        if (gi in highlight) {
                            pushStyle(androidx.compose.ui.text.SpanStyle(color = danger, textDecoration = TextDecoration.Underline))
                            append(g.text)
                            pop()
                        } else if (bright && !g.bright) {
                            pushStyle(androidx.compose.ui.text.SpanStyle(color = muted))
                            append(g.text)
                            pop()
                        } else {
                            append(g.text)
                        }
                    }
                }
                BasicText(text, style = face.copy(color = color))
            }
        } }
    }
}

@Composable
private fun MaybeSelectable(on: Boolean, content: @Composable () -> Unit) =
    if (on) androidx.compose.foundation.text.selection.SelectionContainer(content = content) else content()

fun shortAddress(a: String): String = if (a.length < 16) a else a.substring(0, head(a)) + "…" + a.substring(a.length - 6)

enum class AddressForm {
    FULL, TIGHT, TAIL;

    fun of(a: String): String = when {
        a.length < 16 -> a
        this == FULL -> shortAddress(a)
        this == TIGHT -> a.substring(0, head(a) - 2) + "…" + a.substring(a.length - 4)
        else -> "…" + a.substring(a.length - 6)
    }

    companion object {
        fun pick(rows: List<Pair<String, String?>>, column: Int, gap: Int, width: (String) -> Int): AddressForm {
            fun fits(f: AddressForm) = rows.all { (a, usd) -> width(f.of(a)) + (usd?.let { gap + width(it) } ?: 0) <= column }
            return when {
                fits(FULL) -> FULL
                fits(TIGHT) -> TIGHT
                else -> TAIL
            }
        }
    }
}

enum class RowLineOne {
    FITS, TIME_UNDER, AMOUNT_UNDER;

    companion object {
        fun of(verb: Int, time: Int?, verbWithTime: Int, amount: Int, column: Int, gap: Int): RowLineOne = when {
            verbWithTime + gap + amount <= column -> FITS
            time != null && maxOf(verb, time) + gap + amount <= column -> TIME_UNDER
            else -> AMOUNT_UNDER
        }

        fun timeBesideDollars(time: Int, dollars: Int?, column: Int, gap: Int): Boolean = dollars == null || time + gap + dollars <= column
    }
}

private fun head(a: String): Int = if (a.startsWith("bc1") || a.startsWith("tb1")) 10 else 8

fun spokenShortAddress(a: String, words: UiWords = UiWords()): String =
    if (a.length < 16) a else words.addressEnding(a.substring(0, head(a)), a.substring(a.length - 6))

enum class StepState {
    DONE, ACTIVE,
    WAITING,
    FAILED,
    ENDED,
}

@Composable
fun StepRow(text: String, state: StepState, time: String? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = Shapes.gutter), verticalAlignment = Alignment.CenterVertically) {
        StepDot(state)
        Spacer(Modifier.width(16.dp))
        Txt(text, T.body, modifier = Modifier.weight(1f))
        if (time != null) Txt(time, T.uiRegular, colors.ink2)
    }
    Divider()
}

@Composable
private fun StepDot(state: StepState) {
    val c = colors
    when (state) {
        StepState.DONE -> Box(Modifier.size(28.dp).clip(CircleShape).background(c.doneDot), contentAlignment = Alignment.Center) {
            Icon(Icons.Check, c.doneCheck, 16.dp)
        }
        StepState.ACTIVE -> Canvas(Modifier.size(28.dp)) {
            drawCircle(c.line, style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()))
            drawArc(c.accent, -90f, 90f, false, style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()))
        }
        StepState.WAITING -> Box(Modifier.size(28.dp).clip(CircleShape).border(2.dp, c.lineStrong, CircleShape))
        StepState.FAILED -> Box(Modifier.size(28.dp).clip(CircleShape).border(2.dp, c.lineStrong, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.BadgeX, c.danger, 14.dp)
        }
        StepState.ENDED -> Box(Modifier.size(28.dp).clip(CircleShape).background(c.line), contentAlignment = Alignment.Center) {
            Icon(Icons.BadgeDash, c.ink2, 16.dp)
        }
    }
}

@Composable
fun QrImage(size: Int, modules: ByteArray, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(Shapes.card)).background(Color.White).border(1.dp, colors.line, RoundedCornerShape(Shapes.card))
            .padding(16.dp),
    ) {
        Canvas(Modifier.size(220.dp)) {
            val cell = this.size.width / size
            for (y in 0 until size) for (x in 0 until size) {
                if (modules[y * size + x].toInt() == 1) {
                    drawRect(Color(0xFF15191E), androidx.compose.ui.geometry.Offset(x * cell, y * cell), androidx.compose.ui.geometry.Size(cell + 0.5f, cell + 0.5f))
                }
            }
        }
    }
}

val LocalSheetSettled = androidx.compose.runtime.compositionLocalOf<() -> Boolean> { { true } }

@Composable
fun Sheet(
    title: String, onClose: () -> Unit, capped: Boolean = false,
    draggable: Boolean = false,
    openExpanded: Boolean = false,
    titleAction: (@Composable () -> Unit)? = null,
    centred: Boolean = false,
    titleLead: (@Composable () -> Unit)? = null,
    titleContent: (@Composable RowScope.() -> Unit)? = null,
    plain: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val words = LocalUiWords.current
    val progress = remember { androidx.compose.animation.core.Animatable(0f) }
    var closing by remember { androidx.compose.runtime.mutableStateOf(false) }
    val animated = remember { android.animation.ValueAnimator.areAnimatorsEnabled() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val sheetEase = remember { androidx.compose.animation.core.CubicBezierEasing(0.2f, 0f, 0f, 1f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (animated) progress.animateTo(1f, androidx.compose.animation.core.tween(250, easing = sheetEase))
        else kotlinx.coroutines.withContext(OneTimeScale) { progress.animateTo(1f, androidx.compose.animation.core.tween(150, easing = androidx.compose.animation.core.LinearEasing)) }
    }
    val close: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch {
                if (animated) progress.animateTo(0f, androidx.compose.animation.core.tween(200, easing = sheetEase))
                else kotlinx.coroutines.withContext(OneTimeScale) { progress.animateTo(0f, androidx.compose.animation.core.tween(150, easing = androidx.compose.animation.core.LinearEasing)) }
                onClose()
            }
        }
    }
    val screenHeightPx = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    ModalWindow(onDismiss = close, sheet = true, shown = { progress.value }, scrimTapNode = true, modifier = Modifier.onSizeChanged { screenHeightPx.floatValue = it.height.toFloat() }) {
        val dragOn = draggable && capped
        val density = androidx.compose.ui.platform.LocalDensity.current
        val screenH = screenHeightPx.floatValue
        var fullH by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
        var sheetH by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
        var limit by remember { androidx.compose.runtime.mutableFloatStateOf(Float.NaN) }
        var drop by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
        val halfH = if (fullH > 0f) minOf(fullH, screenH * 0.55f) else Float.NaN
        val current = { if (limit.isNaN()) (if (openExpanded) fullH else halfH) else limit }
        val settle: (Float, Float) -> Unit = { toLimit, v ->
            scope.launch {
                androidx.compose.animation.core.animate(drop, 0f, initialVelocity = v) { x, _ -> drop = x }
            }
            scope.launch {
                androidx.compose.animation.core.animate(minOf(current(), sheetH.coerceAtLeast(1f)), toLimit) { x, _ -> limit = x }
            }
        }
        val onDrag: (Float) -> Unit = { dy ->
            val visible = minOf(current(), sheetH)
            if (dy < 0f) {
                val fromDrop = minOf(drop, -dy)
                drop -= fromDrop
                limit = minOf(fullH, visible + (-dy - fromDrop))
            } else {
                val shrink = minOf((visible - minOf(halfH, sheetH)).coerceAtLeast(0f), dy)
                limit = visible - shrink
                drop += dy - shrink
            }
        }
        val onRelease: (Float) -> Unit = { v ->
            val flingDown = with(density) { 1200.dp.toPx() }
            if (drop > sheetH * 0.25f || (drop > 0f && v > flingDown)) {
                close()
            } else {
                val mid = (halfH + fullH) / 2
                settle(if (v < -flingDown || (v <= flingDown && current() > mid)) fullH else halfH, v)
            }
        }
        Box(
            (if (capped) Modifier.fillMaxSize().statusBarsPadding().padding(top = 72.dp) else Modifier.fillMaxWidth())
                .then(if (dragOn) Modifier.onSizeChanged { fullH = it.height.toFloat() } else Modifier),
            contentAlignment = Alignment.BottomCenter,
        ) {
        Column(
            Modifier.fillMaxWidth()
                .then(
                    if (dragOn && !halfH.isNaN()) Modifier.heightIn(max = with(density) { current().toDp() }).onSizeChanged { sheetH = it.height.toFloat() }
                    else Modifier,
                )
                .graphicsLayer {
                    if (animated) translationY = (1f - progress.value) * size.height + drop else { alpha = progress.value; translationY = drop }
                }
                .clip(RoundedCornerShape(topStart = Shapes.sheet, topEnd = Shapes.sheet)).background(colors.raised)
                .sheetEdge(colors.line)
                .clickable(remember { MutableInteractionSource() }, null) {}.navigationBarsPadding().padding(bottom = if (centred) 12.dp else 16.dp)
                .then(if (closing) Modifier.clearAndSetSemantics { }.pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.forEach { it.consume() } } } else Modifier.semantics { paneTitle = title }),
        ) {
            if (dragOn) {
                Box(
                    Modifier.fillMaxWidth().height(if (centred) 20.dp else 24.dp)
                        .draggable(
                            androidx.compose.foundation.gestures.rememberDraggableState(onDrag),
                            androidx.compose.foundation.gestures.Orientation.Vertical,
                            onDragStopped = { v -> onRelease(v) },
                        )
                        .semantics {
                            contentDescription = words.dragHandle
                            customActions = listOf(
                                androidx.compose.ui.semantics.CustomAccessibilityAction(words.expand) { settle(fullH, 0f); true },
                                androidx.compose.ui.semantics.CustomAccessibilityAction(words.collapse) { settle(halfH, 0f); true },
                                androidx.compose.ui.semantics.CustomAccessibilityAction(words.close) { close(); true },
                            )
                        },
                    contentAlignment = Alignment.TopCenter,
                ) {
                    if (centred) SheetGrip(Modifier.padding(top = 8.dp))
                    else Box(Modifier.padding(top = 10.dp).width(36.dp).height(4.dp).clip(CircleShape).background(colors.handle))
                }
            } else if (centred || plain) {
                Box(Modifier.fillMaxWidth().height(if (plain) 12.dp else 20.dp), contentAlignment = Alignment.TopCenter) { SheetGrip(Modifier.padding(top = 8.dp)) }
            } else {
                Box(Modifier.fillMaxWidth().padding(top = 10.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.width(36.dp).height(4.dp).clip(CircleShape).background(colors.handle))
                }
            }
            if (plain) {
                Heading(
                    title, T.title.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                    Modifier.fillMaxWidth().padding(start = Shapes.gutter, end = Shapes.gutter, top = 6.dp),
                )
            } else if (centred) {
                Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Txt(
                        title, T.bodyMedium.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                        modifier = Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 72.dp).semantics { heading() },
                        maxLines = 1,
                    )
                    if (titleAction != null) Box(Modifier.align(Alignment.CenterStart).padding(start = 8.dp)) { titleAction() }
                    SheetCloseChip(close, Modifier.align(Alignment.CenterEnd).padding(end = 8.dp))
                }
            } else if (titleContent != null) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = Shapes.gutter, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    titleContent()
                    SheetCloseChip(close)
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(start = Shapes.gutter, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (titleLead != null) {
                        titleLead()
                        Spacer(Modifier.width(12.dp))
                    }
                    Heading(title, T.title, Modifier.weight(1f))
                    titleAction?.invoke()
                    IconButton(Icons.Close, LocalUiWords.current.close, close)
                }
                Divider()
            }
            val settled = remember(dragOn) { { progress.value >= 1f && (!dragOn || fullH > 0f) } }
            androidx.compose.runtime.CompositionLocalProvider(LocalSheetSettled provides settled) { content() }
        }
        }
    }
}

@Composable
fun SheetGrip(modifier: Modifier = Modifier) =
    Box(modifier.width(32.dp).height(4.dp).clip(CircleShape).background(colors.handle.copy(alpha = 0.7f)))

@Composable
fun SheetCloseChip(close: () -> Unit, modifier: Modifier = Modifier) {
    val words = LocalUiWords.current
    Box(
        modifier.size(48.dp).clip(CircleShape)
            .clickable(role = Role.Button, onClick = close)
            .clearAndSetSemantics { contentDescription = words.close; role = Role.Button; onClick { close(); true } },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(sheetChipFill), contentAlignment = Alignment.Center) {
            Icon(Icons.Close, colors.ink, 20.dp)
        }
    }
}

private val sheetChipFill: Color
    @Composable get() = if (colors === LightColors) Color.Black.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.07f)

@Composable
fun SheetTextButton(text: String, spoken: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = spoken }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Txt(text, T.meta.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), colors.ink2, maxLines = 1, speak = false)
    }
}

fun Modifier.sheetEdge(color: Color, radius: Dp = Shapes.sheet): Modifier = drawWithContent {
    drawContent()
    val w = 1.dp.toPx()
    val r = radius.toPx()
    clipRect {
        drawRoundRect(
            color,
            topLeft = androidx.compose.ui.geometry.Offset(w / 2, w / 2),
            size = androidx.compose.ui.geometry.Size(size.width - w, size.height + 2 * r),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(r - w / 2),
            style = androidx.compose.ui.graphics.drawscope.Stroke(w),
        )
    }
}

@Composable
fun BareSheet(label: String, onClose: () -> Unit, content: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    val progress = remember { androidx.compose.animation.core.Animatable(0f) }
    val drop = remember { androidx.compose.animation.core.Animatable(0f) }
    var closing by remember { androidx.compose.runtime.mutableStateOf(false) }
    val animated = remember { android.animation.ValueAnimator.areAnimatorsEnabled() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val sheetEase = remember { androidx.compose.animation.core.CubicBezierEasing(0.2f, 0f, 0f, 1f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (animated) progress.animateTo(1f, androidx.compose.animation.core.tween(250, easing = sheetEase))
        else kotlinx.coroutines.withContext(OneTimeScale) { progress.animateTo(1f, androidx.compose.animation.core.tween(150, easing = androidx.compose.animation.core.LinearEasing)) }
    }
    val close: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch {
                if (animated) progress.animateTo(0f, androidx.compose.animation.core.tween(200, easing = sheetEase))
                else kotlinx.coroutines.withContext(OneTimeScale) { progress.animateTo(0f, androidx.compose.animation.core.tween(150, easing = androidx.compose.animation.core.LinearEasing)) }
                onClose()
            }
        }
    }
    val density = LocalDensity.current
    val tapSlop = with(density) { 8.dp.toPx() }
    val closeAt = with(density) { 48.dp.toPx() }
    ModalWindow(onDismiss = close, sheet = true, shown = { progress.value }, scrimTapNode = true) {
        Column(
            Modifier.fillMaxWidth()
                .graphicsLayer {
                    if (animated) translationY = (1f - progress.value) * size.height + drop.value else { alpha = progress.value; translationY = drop.value }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        var dy = 0f
                        var swiping = false
                        while (true) {
                            val ev = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) {
                                if (swiping) {
                                    ch.consume()
                                    if (dy > closeAt) close() else scope.launch { drop.animateTo(0f, androidx.compose.animation.core.spring()) }
                                }
                                break
                            }
                            dy += ch.position.y - ch.previousPosition.y
                            if (!swiping && kotlin.math.abs(dy) >= tapSlop) swiping = true
                            if (swiping) {
                                ch.consume()
                                val to = dy.coerceAtLeast(0f)
                                scope.launch { drop.snapTo(to) }
                            }
                        }
                    }
                }
                .clip(RoundedCornerShape(topStart = Shapes.sheet, topEnd = Shapes.sheet)).background(colors.raised)
                .sheetEdge(colors.line)
                .clickable(remember { MutableInteractionSource() }, null) {}.navigationBarsPadding().padding(bottom = 16.dp)
                .then(if (closing) Modifier.clearAndSetSemantics { }.pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.forEach { it.consume() } } } else Modifier.semantics { paneTitle = label }),
        ) {
            SheetHandle()
            content(close)
        }
    }
}

private object OneTimeScale : androidx.compose.ui.MotionDurationScale {
    override val scaleFactor: Float get() = 1f
}

@Composable
fun ModalWindow(
    onDismiss: () -> Unit,
    sheet: Boolean = false,
    shown: () -> Float = { 1f },
    scrimTapNode: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = androidx.compose.ui.platform.LocalView.current
        val light = colors === LightColors
        androidx.compose.runtime.SideEffect {
            (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.let { w ->
                if (sheet) androidx.core.view.WindowCompat.getInsetsController(w, view).isAppearanceLightNavigationBars = light
                @Suppress("DEPRECATION")
                w.navigationBarColor = android.graphics.Color.TRANSPARENT
                w.isNavigationBarContrastEnforced = false
                w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                w.setWindowAnimations(0)
            }
        }
        Box(
            Modifier.fillMaxSize().then(modifier)
                .graphicsLayer { alpha = shown(); compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha }
                .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = if (sheet) 0.45f else 0.65f))
                .then(
                    if (scrimTapNode) Modifier.clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss)
                    else Modifier.pointerInput(Unit) { detectTapGestures { onDismiss() } },
                )
                .then(if (sheet) Modifier else Modifier.safeDrawingPadding()),
            contentAlignment = if (sheet) Alignment.BottomCenter else Alignment.Center,
        ) {
            if (sheet) {
                content()
            } else {
                Box(Modifier.pointerInput(Unit) { detectTapGestures { } }, contentAlignment = Alignment.Center) {
                    content()
                }
            }
        }
    }
}

@Composable
fun ConfirmDialog(title: String, text: String?, confirm: String, onConfirm: () -> Unit, onCancel: () -> Unit, danger: Boolean = true) {
    ModalWindow(onDismiss = onCancel) {
        Column(
            Modifier.padding(horizontal = 24.dp).fillMaxWidth().clip(RoundedCornerShape(Shapes.dialog)).background(colors.raised)
                .padding(24.dp).semantics { paneTitle = title },
        ) {
            Heading(title, T.title)
            text?.let { Gap(12.dp); Txt(it, T.body, colors.ink2) }
            Gap(16.dp)
            DialogButtons(
                cancel = { LinkButton(LocalUiWords.current.cancel, onCancel, colors.ink) },
                confirm = { LinkButton(confirm, onConfirm, if (danger) colors.danger else colors.accentText) },
            )
        }
    }
}

@Composable
fun DialogButtons(cancel: @Composable () -> Unit, confirm: @Composable () -> Unit, gap: Dp = 8.dp) {
    androidx.compose.ui.layout.Layout(contents = listOf(cancel, confirm)) { (c, k), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val cp = c.first().measure(loose)
        val kp = k.first().measure(loose)
        val g = gap.roundToPx()
        val w = constraints.maxWidth
        if (cp.width + g + kp.width <= w) {
            val h = maxOf(cp.height, kp.height)
            layout(w, h) {
                kp.placeRelative(w - kp.width, (h - kp.height) / 2)
                cp.placeRelative(w - kp.width - g - cp.width, (h - cp.height) / 2)
            }
        } else {
            layout(w, kp.height + cp.height) {
                kp.placeRelative(w - kp.width, 0)
                cp.placeRelative(w - cp.width, kp.height)
            }
        }
    }
}

fun Modifier.fieldBox(focused: Boolean, error: Boolean, c: FlickColors): Modifier {
    val border = when {
        error -> c.danger
        focused -> c.accentText
        else -> c.lineStrong
    }
    return clip(RoundedCornerShape(Shapes.input)).background(c.field).border(if (focused || error) 2.dp else 1.5.dp, border, RoundedCornerShape(Shapes.input))
}
