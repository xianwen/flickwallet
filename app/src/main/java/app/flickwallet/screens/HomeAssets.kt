package app.flickwallet.screens

import app.flickwallet.ui.ButtonAction
import app.flickwallet.R
import app.flickwallet.model.AppText
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import app.flickwallet.data.format.AssetDisplay
import app.flickwallet.data.format.AssetLine
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.AssetSort
import app.flickwallet.ui.CoinIcon
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.LocalInCard
import app.flickwallet.ui.homeCard
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.ui.fadeInOnChange
import app.flickwallet.model.spokenAmount

fun AssetSort.Mode.label() = when (this) {
    AssetSort.Mode.DEFAULT -> AppText(R.string.sort_default)
    AssetSort.Mode.BALANCE -> AppText(R.string.sort_balance)
    AssetSort.Mode.CUSTOM -> AppText(R.string.sort_custom)
}

object AssetTags {
    const val HEADER = "assets-header"
    const val SORT = "assets-sort"
    const val VISIBLE = "assets-visible-card"
    const val HIDDEN = "assets-hidden-card"
    const val HIDE_SMALL = "assets-hide-small"
    fun option(m: AssetSort.Mode) = "assets-sort-${m.name}"
    fun control(a: AssetId) = "assets-control-${a.name}"
    fun choice(c: AssetSort.Choice) = "assets-choice-${c.name}"
    const val MENU = "assets-visibility-menu"
    fun grip(a: AssetId) = "assets-grip-${a.name}"
    fun body(a: AssetId) = "assets-body-${a.name}"
    fun chip(a: AssetId) = "assets-chip-${a.name}"
}

@Composable
fun AssetsHeader(showZero: Boolean? = null, title: String? = AppText(R.string.settings_assets), strong: Boolean = false, onToggle: () -> Unit = {}) {
    Box(Modifier.fillMaxWidth().height(SECTION_SLOT).padding(horizontal = Shapes.homeAxis).testTag(AssetTags.HEADER)) {
        if (title != null) Txt(
            title, if (strong) T.ui else T.group, if (strong) colors.ink else colors.ink2,
            Modifier.layout { m, c ->
                val p = m.measure(androidx.compose.ui.unit.Constraints(minWidth = c.maxWidth, maxWidth = c.maxWidth))
                val base = p[androidx.compose.ui.layout.FirstBaseline].takeIf { it != androidx.compose.ui.layout.AlignmentLine.Unspecified } ?: p.height
                layout(p.width, p.height) { p.place(0, c.maxHeight - ASSETS_BASELINE_UP.roundToPx() - base) }
            }.semantics { heading() },
        )
        if (showZero != null) ZeroChevron(showZero, onToggle)
    }
}

internal val ZERO_CHEVRON_INK = Color(0xFF7F8C99)

internal val ZERO_TARGET_W = 115.dp
internal val ZERO_TARGET_H = 48.dp

private val ZERO_ICON = 20.dp

private val ZERO_ICON_END = 1.dp

private val ZERO_TARGET_OUT = Shapes.homeAxis - (SEE_ALL_END + 8.dp)

@Composable
private fun ZeroChevron(showZero: Boolean, onToggle: () -> Unit) {
    val action = AppText(if (showZero) R.string.assets_fewer else R.string.assets_more)
    Box(
        Modifier
            .layout { m, c ->
                val w = ZERO_TARGET_W.roundToPx()
                val h = ZERO_TARGET_H.roundToPx()
                val out = ZERO_TARGET_OUT.roundToPx()
                val p = m.measure(androidx.compose.ui.unit.Constraints.fixed(w, h))
                layout(c.maxWidth, c.maxHeight) { p.place(c.maxWidth - w + out, 0) }
            }
            .testTag(HomeTags.ZERO_TOGGLE)
            .clickable(role = Role.Button, onClickLabel = action, onClick = onToggle)
            .clearAndSetSemantics {
                contentDescription = action
                role = Role.Button
                onClick(action) { onToggle(); true }
            },
    ) {
        Icon(
            if (showZero) Icons.ChevronUp else Icons.ChevronDown, ZERO_CHEVRON_INK, ZERO_ICON,
            Modifier.layout { m, c ->
                val p = m.measure(c.copy(minWidth = 0, minHeight = 0))
                val mid = c.maxHeight - (4.dp + ASSETS_BASELINE_UP + 5.dp).roundToPx()
                layout(c.maxWidth, c.maxHeight) { p.place(c.maxWidth - ZERO_ICON_END.roundToPx() - p.width, mid - p.height / 2) }
            },
        )
    }
}

internal val ASSETS_BASELINE_UP = SECTION_BASELINE_UP

internal val HOME_CARD_PAD_V = 4.dp

@Composable
internal fun HomeCard(tag: String, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(LocalInCard provides true) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Shapes.homeCardInset).testTag(tag)
                .clip(RoundedCornerShape(Shapes.card)).background(colors.homeCard).padding(vertical = HOME_CARD_PAD_V),
            content = content,
        )
    }
}

internal fun zeroAmount(s: String): Boolean = s.any { it.isDigit() } && s.none { it in '1'..'9' }

@Composable
internal fun SortDropdown(mode: AssetSort.Mode, onPick: (AssetSort.Mode) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val below = with(LocalDensity.current) { 52.dp.roundToPx() }
    Box {
        Row(
            Modifier.width(152.dp).height(48.dp).clip(RoundedCornerShape(12.dp)).background(colors.mutedBg)
                .clickable(role = Role.Button) { open = !open }
                .testTag(AssetTags.SORT)
                .clearAndSetSemantics {
                    contentDescription = AppText(R.string.sort_spoken, mode.label())
                    role = Role.Button
                    stateDescription = AppText(if (open) R.string.state_expanded else R.string.state_collapsed)
                    onClick { open = !open; true }
                }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Sort, colors.ink2, 20.dp)
            Spacer(Modifier.width(8.dp))
            Txt(mode.label(), T.ui.copy(fontWeight = FontWeight.SemiBold), colors.ink, Modifier.weight(1f), maxLines = 1)
            Icon(if (open) Icons.ChevronUp else Icons.ChevronDown, colors.ink2, 20.dp)
        }
        if (open) {
            Popup(offset = IntOffset(0, below), onDismissRequest = { open = false }, properties = PopupProperties(focusable = true)) {
                val shape = RoundedCornerShape(12.dp)
                Column(
                    Modifier.width(152.dp).shadow(8.dp, shape).clip(shape).background(colors.raised).border(1.dp, colors.line, shape)
                        .padding(vertical = 4.dp),
                ) {
                    AssetSort.Mode.entries.forEach { m ->
                        Row(
                            Modifier.fillMaxWidth().height(48.dp)
                                .selectable(selected = m == mode, role = Role.RadioButton) { open = false; onPick(m) }
                                .testTag(AssetTags.option(m))
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (m == mode) Icon(Icons.Check, colors.accentText, 20.dp) else Spacer(Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Txt(m.label(), T.body, colors.ink, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

enum class RowFace {
    ASSET, TOKEN, NETWORK, SYMBOL, CHAIN, BREAKDOWN, PAGE;

    fun coin(a: AssetId): String = if (this == TOKEN) HomeFormat.token(a) else HomeFormat.coin(a)

    fun name(a: AssetId): String = when (this) {
        NETWORK -> if (a.pegged) HomeFormat.name(a) else HomeFormat.network(a) ?: HomeFormat.name(a)
        SYMBOL -> a.symbol
        PAGE -> a.ticker
        BREAKDOWN -> if (usdcStack(a)) a.ticker else a.chain.code + "-" + a.ticker
        ASSET, TOKEN, CHAIN -> HomeFormat.name(a)
    }

    fun network(a: AssetId): String? = when {
        this == ASSET || (this == NETWORK && a.pegged) -> HomeFormat.network(a)
        this == BREAKDOWN && usdcStack(a) -> HomeFormat.network(a)
        else -> null
    }

    fun stacked(a: AssetId): Boolean = this == BREAKDOWN && usdcStack(a)

    private fun usdcStack(a: AssetId) = a.token == AssetId.USDC_ETH

    fun said(a: AssetId): String = if (this == TOKEN) HomeFormat.name(a) else HomeFormat.fullName(a, app.flickwallet.model.AppFormatWords.current)

    companion object {
        fun home(watch: Boolean) = if (watch) CHAIN else TOKEN

        fun own(a: AssetId, chain: app.flickwallet.core.ChainKind?): AssetId =
            chain?.let { c -> AssetId.entries.firstOrNull { it.token == a.token && it.chain == c } } ?: a
    }
}

@Composable
fun AssetRow(line: AssetLine, display: AssetDisplay, face: RowFace = RowFace.ASSET, enabled: Boolean = true, sub: String? = null, onClick: (() -> Unit)?) {
    val stack = LocalConfiguration.current.fontScale >= 1.5f
    val v = display.value(line)
    val note = line.inFlight.removePrefix(", ")
    val name = face.name(line.asset)
    val network = face.network(line.asset)
    val said = buildString {
        append(face.said(line.asset)).append(", ")
        sub?.let { append(it).append(", ") }
        append(spokenValue(v))
        if (note.isNotEmpty()) append(". ").append(spokenAmount(note))
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .then(if (enabled) Modifier else Modifier.alpha(0.45f))
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = ButtonAction.of(enabled, onClick).click) else Modifier)
            .clearAndSetSemantics {
                contentDescription = said
                if (onClick != null) role = Role.Button
                if (!enabled) disabled()
            }
            .padding(horizontal = if (LocalInCard.current) Shapes.cardPad else Shapes.gutter, vertical = 8.dp),
        verticalAlignment = if (stack) Alignment.Top else Alignment.CenterVertically,
    ) {
        CoinIcon(face.coin(line.asset))
        Spacer(Modifier.width(12.dp))
        if (stack) {
            Column(Modifier.weight(1f)) {
                AssetName(name, network, stacked = face.stacked(line.asset))
                sub?.let { Txt(it, T.uiRegular, colors.ink2) }
                if (note.isNotEmpty()) Txt(note, T.meta, colors.warn)
                Value(v, TextAlign.Start, home = true)
            }
        } else {
            NameAndValue(
                name,
                name = {
                    Column {
                        AssetName(name, network, stacked = face.stacked(line.asset))
                        sub?.let { Txt(it, T.uiRegular, colors.ink2) }
                        if (note.isNotEmpty()) Txt(note, T.meta, colors.warn)
                    }
                },
                value = { Value(v, TextAlign.End, home = true) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
internal fun NameAndValue(nameText: String, name: @Composable () -> Unit, value: @Composable () -> Unit, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val style = T.body
    val scale = LocalConfiguration.current.fontScale
    val longest = remember(nameText, style, scale) {
        nameText.split(' ').filter { it.isNotEmpty() }.maxOfOrNull { measurer.measure(it, style, maxLines = 1).size.width } ?: 0
    }
    val gap = with(LocalDensity.current) { 12.dp.roundToPx() }
    Layout(content = { Box { name() }; Box { value() } }, modifier = modifier) { ms, c ->
        val w = c.maxWidth
        val loose = c.copy(minWidth = 0, minHeight = 0)
        val v = ms[1].measure(loose)
        val room = w - v.width - gap
        if (longest <= room) {
            val n = ms[0].measure(loose.copy(maxWidth = room.coerceAtLeast(0)))
            val h = maxOf(n.height, v.height)
            layout(w, h) {
                n.place(0, (h - n.height) / 2)
                v.place(w - v.width, (h - v.height) / 2)
            }
        } else {
            val n = ms[0].measure(loose)
            layout(w, n.height + v.height) {
                n.place(0, 0)
                v.place(w - v.width, n.height)
            }
        }
    }
}

@Composable
internal fun Value(v: AssetDisplay.Value, align: TextAlign, dim: Boolean = false, disabled: Boolean = false, cue: Boolean = false, fade: Boolean = true, home: Boolean = false) {
    val line = colors.lineStrong
    Column(
        (if (cue) Modifier.drawWithContent {
            drawContent()
            val y = size.height + (if (v.sub != null) 1.dp else 3.dp).toPx()
            val dot = 1.dp.toPx()
            drawLine(line, Offset(0f, y), Offset(size.width, y), strokeWidth = dot, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dot, dot * 2)))
        } else Modifier),
        horizontalAlignment = if (align == TextAlign.End) Alignment.End else Alignment.Start,
    ) {
        val m = if (fade) Modifier.fadeInOnChange(v.main to v.sub) else Modifier
        if (v.unread && !v.readFailed) {
            Box(Modifier.heightIn(min = 24.dp).testTag(HomeTags.VALUE_PENDING), contentAlignment = Alignment.Center) {
                Box(Modifier.width(58.dp).height(12.dp).clip(RoundedCornerShape(6.dp)).background(colors.skeleton))
            }
            return@Column
        }
        val quiet = home && (v.mainMuted || zeroAmount(v.main))
        val mainInk = when { disabled -> colors.ink3; v.mainMuted || dim || quiet -> colors.ink2; else -> colors.ink }
        val mainStyle = if (home && !quiet) T.bodyMedium else T.body
        Txt(v.main, mainStyle.copy(textAlign = align, textDirection = androidx.compose.ui.text.style.TextDirection.Ltr), mainInk, modifier = m, maxLines = 1)
        v.sub?.let { Txt(it, T.meta.copy(textAlign = align, textDirection = androidx.compose.ui.text.style.TextDirection.Ltr), if (disabled) colors.ink3 else colors.ink2, modifier = m, maxLines = 1) }
    }
}

internal fun spokenValue(v: AssetDisplay.Value, between: String = ", "): String = when {
    v.unread && v.readFailed -> AppText(R.string.value_unread_failed)
    v.unread -> AppText(R.string.accounts_balance_not_read)
    else -> buildString {
        append(if (v.mainMuted) AppText(R.string.value_usd_pending) else spokenAmount(v.main))
        v.sub?.let { append(between).append(if (v.subMuted) AppText(R.string.value_usd_pending) else spokenAmount(it)) }
    }
}

@Composable
internal fun AssetName(name: String, network: String?, modifier: Modifier = Modifier, color: Color = colors.ink, nameStyle: androidx.compose.ui.text.TextStyle = T.body, stacked: Boolean = false) {
    if (network == null) {
        Txt(name, nameStyle, color, modifier)
        return
    }
    val gap = with(LocalDensity.current) { 6.dp.roundToPx() }
    Layout(
        content = {
            Txt(name, nameStyle, color)
            Txt(network, T.meta, colors.ink2, maxLines = 1)
        },
        modifier = modifier,
    ) { ms, c ->
        val loose = c.copy(minWidth = 0, minHeight = 0)
        val n = ms[0].measure(loose)
        val l = ms[1].measure(loose)
        if (!stacked && n.width + gap + l.width <= c.maxWidth) {
            val top = maxOf(n[FirstBaseline], l[FirstBaseline])
            val ny = top - n[FirstBaseline]
            val ly = top - l[FirstBaseline]
            layout(n.width + gap + l.width, maxOf(ny + n.height, ly + l.height)) {
                n.place(0, ny)
                l.place(n.width + gap, ly)
            }
        } else {
            layout(maxOf(n.width, l.width), n.height + l.height) {
                n.place(0, 0)
                l.place(0, n.height)
            }
        }
    }
}

private val app.flickwallet.core.ChainKind.code: String
    get() = when (this) {
        app.flickwallet.core.ChainKind.ETH -> AssetId.ETH.symbol
        app.flickwallet.core.ChainKind.TRON -> AssetId.TRX.symbol
        app.flickwallet.core.ChainKind.SOLANA -> AssetId.SOL.symbol
        app.flickwallet.core.ChainKind.BNB -> AssetId.BNB.symbol
        app.flickwallet.core.ChainKind.BTC -> AssetId.BTC.symbol
    }
