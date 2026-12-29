package app.flickwallet.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.data.format.AssetDisplay
import app.flickwallet.data.format.forAsset
import app.flickwallet.data.format.AssetLine
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.AssetSort
import androidx.annotation.StringRes
import app.flickwallet.R
import app.flickwallet.model.AppModel
import app.flickwallet.model.AppText
import app.flickwallet.model.UsdText
import app.flickwallet.nav.Nav
import app.flickwallet.ui.Card
import app.flickwallet.ui.CoinIcon
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.NavBarSpace
import app.flickwallet.ui.Screen
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.ToggleRow
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

@Composable
fun AssetsScreen(nav: Nav, model: AppModel) {
    val home by model.home.collectAsStateWithLifecycle()
    val wallet by model.wallet.collectAsStateWithLifecycle()
    val prefOrNull by model.assetSort.collectAsStateWithLifecycle()
    val display by model.display.collectAsStateWithLifecycle()
    val rows = home?.takeIf { wallet == null || it.walletId == wallet?.id }?.view?.rows?.takeIf { home?.view?.loading == false }
    val title = AppText(R.string.settings_assets)
    Screen(pane = title, title = title, onBack = { nav.back() }) {
        val pref = prefOrNull
        if (rows != null && pref != null) {
            AssetsBody(rows, pref, display, update = { model.updateAssetSort(it) }, cycle = { a -> model.setDisplay(a, display.forAsset(a).next()) })
        }
        NavBarSpace()
    }
}

internal val HIDE_SMALL_TITLE: String get() = AppText(R.string.assets_hide_small, AssetState.ONE_DOLLAR)

internal object AssetState {
    val ONE_DOLLAR: String get() = UsdText.symbol + "1"

    enum class Vis(@StringRes private val words: Int, private val withAmount: Boolean = false) {
        ALWAYS_SHOWN(R.string.assets_always_shown),
        ALWAYS_HIDDEN(R.string.assets_always_hidden),
        HIDDEN_UNDER(R.string.assets_hidden_under, withAmount = true),
        SHOWN_UNDER(R.string.assets_shown_under, withAmount = true),
        RECEIVING(R.string.assets_receiving),
        SENDING(R.string.assets_sending);

        val text: String get() = if (withAmount) AppText(words, ONE_DOLLAR) else AppText(words)
    }

    val ALWAYS_SHOWN: String get() = Vis.ALWAYS_SHOWN.text
    val ALWAYS_HIDDEN: String get() = Vis.ALWAYS_HIDDEN.text
    val HIDDEN_UNDER: String get() = Vis.HIDDEN_UNDER.text
    val SHOWN_UNDER: String get() = Vis.SHOWN_UNDER.text
    val RECEIVING: String get() = Vis.RECEIVING.text
    val SENDING: String get() = Vis.SENDING.text

    enum class Glyph { EYE, EYE_OFF, PIN }

    fun label(c: AssetSort.Choice): String = when (c) {
        AssetSort.Choice.AUTO -> AppText(R.string.assets_auto)
        AssetSort.Choice.SHOWN -> ALWAYS_SHOWN
        AssetSort.Choice.HIDDEN -> ALWAYS_HIDDEN
    }

    fun glyph(c: AssetSort.Choice, onHome: Boolean): Glyph = when (c) {
        AssetSort.Choice.AUTO -> if (onHome) Glyph.EYE else Glyph.EYE_OFF
        AssetSort.Choice.SHOWN -> Glyph.PIN
        AssetSort.Choice.HIDDEN -> Glyph.EYE_OFF
    }

    data class Look(val choice: AssetSort.Choice, val glyph: Glyph, val dim: Boolean, val state: Vis?) {
        val fixed: Boolean get() = choice != AssetSort.Choice.AUTO
    }

    fun look(pref: AssetSort.Pref, line: AssetLine, seen: AssetSort.Seen?, grouped: Boolean = false): Look {
        val c = pref.choice(line.asset)
        val onHome = seen?.onHome ?: true
        val state = when (c) {
            AssetSort.Choice.SHOWN -> Vis.ALWAYS_SHOWN
            AssetSort.Choice.HIDDEN -> if (grouped) null else Vis.ALWAYS_HIDDEN
            AssetSort.Choice.AUTO -> when {
                !pref.hideSmall -> null
                seen == AssetSort.Seen.UNDER_ONE -> Vis.HIDDEN_UNDER
                line.underOne && onHome -> Vis.SHOWN_UNDER
                line.busy && line.underOneSettled -> if (line.sending) Vis.SENDING else Vis.RECEIVING
                else -> null
            }
        }
        return Look(c, glyph(c, onHome), !onHome, state)
    }

    fun spoken(name: String, look: Look): String =
        "$name: ${label(look.choice)}" + if (look.state == Vis.HIDDEN_UNDER) ", ${Vis.HIDDEN_UNDER.text}" else ""

    fun said(name: String, value: String, look: Look): String =
        "$name, $value" + (look.state?.let { ", ${it.text.replaceFirstChar { c -> c.lowercaseChar() }}" } ?: "")
}

@Composable
internal fun AssetsBody(
    rows: List<AssetLine>,
    pref: AssetSort.Pref,
    display: Map<AssetId, AssetDisplay>,
    update: ((AssetSort.Pref) -> AssetSort.Pref) -> Unit,
    cycle: (AssetId) -> Unit,
) {
    var grouped by remember { mutableStateOf(pref.hidden) }
    val order = rows.map { it.asset }
    var work by remember { mutableStateOf<List<AssetId>?>(null) }
    var dragId by remember { mutableStateOf<AssetId?>(null) }
    val dragY = remember { mutableFloatStateOf(0f) }
    val heights = remember { mutableStateMapOf<AssetId, Int>() }
    LaunchedEffect(order, pref.mode) {
        val w = work ?: return@LaunchedEffect
        if (dragId == null && (w == order || pref.mode != AssetSort.Mode.CUSTOM || w.toSet() != order.toSet())) work = null
    }
    val shown = work ?: order
    val before = remember { mutableStateOf<List<AssetId>>(emptyList()) }
    val now by rememberUpdatedState(shown)
    val pinned by rememberUpdatedState(grouped + pref.hidden)
    val write by rememberUpdatedState(update)
    val start: (AssetId) -> Unit = { a -> before.value = now; work = now; dragId = a; dragY.floatValue = 0f }
    val drag: (AssetId, Float) -> Unit = { a, dy ->
        val (w, y) = DragReorder.settle(work ?: now, a, dragY.floatValue + dy, { heights[it] ?: 0 }, { it !in pinned }) { l, k, by -> AssetSort.move(l, k, by, pinned) }
        dragY.floatValue = y
        work = w
    }
    val cancel: () -> Unit = {
        dragId = null
        dragY.floatValue = 0f
        work = null
    }
    val end: () -> Unit = {
        val after = work ?: now
        val from = before.value
        dragId = null
        dragY.floatValue = 0f
        if (from == after) work = null else write { it.dropped(from, after, pinned) }
    }
    val byId = rows.associateBy { it.asset }
    val under = rows.associate { it.asset to it.underOne }
    val seen = AssetSort.visibility(pref, under)
    val autoOnHome: (AssetId) -> Boolean = { a -> AssetSort.visibility(pref.choose(a, AssetSort.Choice.AUTO), under)[a]?.onHome != false }
    val main = shown.filter { it !in grouped }.mapNotNull { byId[it] }
    val group = AssetSort.FIXED.filter { it in grouped }.mapNotNull { byId[it] }
    if (main.isNotEmpty()) {
        Box(Modifier.padding(start = Shapes.cardInset, end = Shapes.cardInset, top = 12.dp, bottom = 12.dp)) {
            SortDropdown(pref.mode) { m -> update { it.pick(m) } }
        }
    } else {
        Gap(12.dp)
    }
    Card(tag = AssetTags.HIDE_SMALL) {
        ToggleRow(HIDE_SMALL_TITLE, pref.hideSmall, { on -> update { it.copy(hideSmall = on) } })
    }
    Gap(12.dp)
    if (main.isEmpty() && group.isEmpty()) return
    val choose: (AssetId, AssetSort.Choice) -> Unit = { a, c -> update { it.choose(a, c) } }
    Card(tag = if (main.isNotEmpty()) AssetTags.VISIBLE else null) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val chip = chipSpec(rows, display, maxWidth)
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                val movables = main.filter { it.asset !in pref.hidden }
                main.forEach { line ->
                    androidx.compose.runtime.key(line.asset) {
                        val a = line.asset
                        val lifted = dragId == a
                        val movable = a !in pref.hidden
                        AssetSettingsRow(
                            line, display.forAsset(a), AssetState.look(pref, line, seen[a]),
                            chip = chip, plain = !movable, grip = movable,
                            first = movables.firstOrNull()?.asset == a, last = movables.lastOrNull()?.asset == a,
                            modifier = Modifier.onSizeChanged { heights[a] = it.height }
                                .then(if (lifted) Modifier.zIndex(2f).graphicsLayer { translationY = dragY.floatValue; shadowElevation = 8.dp.toPx(); shape = RoundedCornerShape(12.dp); clip = true } else Modifier)
                                .then(if (lifted) Modifier.background(colors.raised) else Modifier),
                            gripInput = Modifier.pointerInput(a) {
                                detectVerticalDragGestures(
                                    onDragStart = { start(a) },
                                    onDragEnd = { end() },
                                    onDragCancel = { cancel() },
                                ) { change, dy -> change.consume(); drag(a, dy) }
                            },
                            onMove = { by ->
                                val from = now
                                val to = AssetSort.move(from, a, by, pinned)
                                if (to != from) write { it.dropped(from, to, pinned) }
                            },
                            autoOnHome = autoOnHome(a),
                            onChoose = { c -> choose(a, c) },
                            onChip = { cycle(a) },
                        )
                    }
                }
                if (group.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().testTag(AssetTags.HIDDEN)) {
                        Txt(
                            AssetState.ALWAYS_HIDDEN, T.group, colors.ink2,
                            Modifier.fillMaxWidth().padding(start = Shapes.cardPad, end = Shapes.cardPad, top = if (main.isEmpty()) 8.dp else 20.dp, bottom = 4.dp)
                                .semantics { heading() },
                        )
                        group.forEach { line ->
                            androidx.compose.runtime.key(line.asset) {
                                val a = line.asset
                                AssetSettingsRow(
                                    line, display.forAsset(a), AssetState.look(pref, line, seen[a], grouped = a in pref.hidden),
                                    chip = chip, plain = a in pref.hidden, grip = false, first = true, last = true,
                                    modifier = Modifier, gripInput = Modifier, onMove = {},
                                    autoOnHome = autoOnHome(a),
                                    onChoose = { c ->
                                        if (c != AssetSort.Choice.HIDDEN) grouped = grouped - a
                                        choose(a, c)
                                    },
                                    onChip = { cycle(a) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    Gap(16.dp)
}

private val ROW_LEAD = 34.dp
private val COIN = 40.dp
private val NAME_GAP = 12.dp
private val CHIP_GAP = 8.dp
private val CONTROL = VISIBILITY_TARGET
private val ROW_H = 64.dp
internal val ROW_FIXED = ROW_LEAD + COIN + NAME_GAP + CHIP_GAP + CONTROL

@Composable
private fun AssetSettingsRow(
    line: AssetLine,
    display: AssetDisplay,
    look: AssetState.Look,
    chip: ChipSpec,
    plain: Boolean,
    grip: Boolean,
    first: Boolean,
    last: Boolean,
    modifier: Modifier,
    gripInput: Modifier,
    onMove: (Int) -> Unit,
    autoOnHome: Boolean,
    onChoose: (AssetSort.Choice) -> Unit,
    onChip: () -> Unit,
) {
    val a = line.asset
    val v = display.value(line)
    val name = line.name
    val actions = if (!grip) emptyList() else buildList {
        if (!first) add(CustomAccessibilityAction(AppText(R.string.assets_move_up)) { onMove(-1); true })
        if (!last) add(CustomAccessibilityAction(AppText(R.string.assets_move_down)) { onMove(1); true })
    }
    val ink = if (look.dim) colors.ink2 else colors.ink
    var open by remember { mutableStateOf(false) }
    val value = @Composable { ValueChip(v, name, chip, dim = look.dim, plain = plain, onClick = onChip, tag = AssetTags.chip(a)) }
    Box(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().height(maxOf(ROW_H, chip.size.height + 10.dp)).padding(start = ROW_LEAD), verticalAlignment = Alignment.CenterVertically) {
                    CoinIcon(RowFace.TOKEN.coin(a), markAlpha = if (look.dim) 0.45f else 1f)
                    Spacer(Modifier.width(NAME_GAP))
                    Column(
                        Modifier.weight(1f).testTag(AssetTags.body(a)).clearAndSetSemantics {
                            contentDescription = AssetState.said(name, spokenValue(v), look)
                            if (actions.isNotEmpty()) customActions = actions
                        },
                    ) {
                        Txt(line.name, T.body, ink, maxLines = 1)
                    }
                    if (!chip.stacked) {
                        Spacer(Modifier.width(CHIP_GAP))
                        value()
                    }
                    Box {
                        VisibilityControl(name, look, open, Modifier.testTag(AssetTags.control(a))) { open = true }
                        if (open && chip.stacked) VisibilityMenu(look.choice, autoOnHome, onDismiss = { open = false }) { c -> open = false; if (c != look.choice) onChoose(c) }
                    }
                }
                if (grip) {
                    Icon(Icons.Grip, colors.ink2, 24.dp, Modifier.align(Alignment.CenterStart).padding(start = 4.5.dp))
                    Box(Modifier.align(Alignment.CenterStart).size(48.dp).then(gripInput).testTag(AssetTags.grip(a)).clearAndSetSemantics { })
                }
            }
            if (chip.stacked) {
                Box(Modifier.fillMaxWidth().padding(start = ROW_LEAD, end = CONTROL, bottom = 8.dp), contentAlignment = Alignment.CenterEnd) { value() }
            }
        }
        if (open && !chip.stacked) VisibilityMenu(look.choice, autoOnHome, onDismiss = { open = false }) { c -> open = false; if (c != look.choice) onChoose(c) }
    }
}

@Composable
private fun VisibilityControl(name: String, look: AssetState.Look, open: Boolean, modifier: Modifier, onClick: () -> Unit) =
    VisibilityButton(
        look.glyph, look.fixed, Role.DropdownList, modifier,
        said = {
            contentDescription = AssetState.spoken(name, look)
            stateDescription = AppText(if (open) R.string.state_expanded else R.string.state_collapsed)
            onClick(AppText(R.string.assets_change_visibility)) { onClick(); true }
        },
        onClick = onClick,
    )

@Composable
private fun VisibilityMenu(current: AssetSort.Choice, autoOnHome: Boolean, onDismiss: () -> Unit, onPick: (AssetSort.Choice) -> Unit) {
    val density = LocalDensity.current
    val provider = remember(density) { MenuPosition(with(density) { 4.dp.roundToPx() }, with(density) { 8.dp.roundToPx() }) }
    Popup(popupPositionProvider = provider, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        val shape = RoundedCornerShape(12.dp)
        Column(
            Modifier.width(IntrinsicSize.Max).widthIn(min = 216.dp).shadow(8.dp, shape).clip(shape).background(colors.raised).border(1.dp, colors.line, shape)
                .padding(vertical = 4.dp).selectableGroup().testTag(AssetTags.MENU),
        ) {
            AssetSort.Choice.entries.forEach { c ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .selectable(selected = c == current, role = Role.RadioButton) { onPick(c) }
                        .testTag(AssetTags.choice(c))
                        .padding(start = 16.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    VisibilityGlyph(AssetState.glyph(c, autoOnHome), fixed = c != AssetSort.Choice.AUTO)
                    Spacer(Modifier.width(16.dp))
                    Txt(AssetState.label(c), T.body, colors.ink, maxLines = 1)
                    Spacer(Modifier.weight(1f).widthIn(min = 16.dp))
                    if (c == current) Icon(Icons.Check, colors.accentText, 20.dp) else Spacer(Modifier.size(20.dp))
                }
            }
        }
    }
}

internal class MenuPosition(private val inset: Int, private val margin: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = (anchorBounds.right - inset - popupContentSize.width).coerceIn(0, maxOf(0, windowSize.width - popupContentSize.width))
        val below = anchorBounds.bottom
        val y = if (below + popupContentSize.height <= windowSize.height - margin) below else (anchorBounds.top - popupContentSize.height).coerceAtLeast(0)
        return IntOffset(x, y)
    }
}

internal val STACK_BELOW = 88.dp
private val CHIP_PAD_X = 8.dp
private val CHIP_PAD_Y = 5.dp
internal val CHIP_PAD = CHIP_PAD_X * 2 + 2.dp
internal const val CHIP_MAX_SP = 17f
internal const val CHIP_MIN_SP = 12f
internal const val CHIP_SUB_SP = 15f

internal data class ChipSpec(val size: DpSize, val mainSp: Float, val stacked: Boolean) {
    val subSp: Float get() = minOf(mainSp, CHIP_SUB_SP)
}

internal fun chipFontSize(room: Float, widest: (sp: Float) -> Float): Float {
    var sp = CHIP_MAX_SP
    while (sp > CHIP_MIN_SP && widest(sp) + CHIP_PAD.value > room) sp -= 0.5f
    return sp
}

internal fun chipBox(room: Float, widest: (sp: Float) -> Float): Pair<Float, Float> =
    minOf(widest(CHIP_MAX_SP) + CHIP_PAD.value, room) to chipFontSize(room, widest)

@Composable
private fun chipSpec(rows: List<AssetLine>, display: Map<AssetId, AssetDisplay>, width: Dp): ChipSpec {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val values = rows.map { display.forAsset(it.asset).value(it) }.distinct()
    val names = rows.map { it.name to T.body }.distinct()
    return remember(values, names, width, density) {
        with(density) {
            fun w(text: String, style: TextStyle) = measurer.measure(text, style, maxLines = 1).size.width.toDp().value
            val widest = { sp: Float ->
                values.maxOfOrNull { v -> maxOf(w(v.main, T.body.copy(fontSize = sp.sp)), v.sub?.let { w(it, T.meta.copy(fontSize = minOf(sp, CHIP_SUB_SP).sp)) } ?: 0f) } ?: 0f
            }
            val beside = width.value - ROW_FIXED.value - (names.maxOfOrNull { (t, s) -> w(t, s) } ?: 0f)
            val stacked = beside < STACK_BELOW.value * fontScale
            val room = if (stacked) width.value - ROW_LEAD.value - CONTROL.value else beside
            val (boxW, sp) = chipBox(room, widest)
            val boxH = T.body.lineHeight.toDp() + T.meta.lineHeight.toDp() + CHIP_PAD_Y * 2
            ChipSpec(DpSize(boxW.dp, boxH), sp, stacked)
        }
    }
}

@Composable
private fun ValueChip(v: AssetDisplay.Value, name: String, spec: ChipSpec, dim: Boolean, plain: Boolean, onClick: () -> Unit, tag: String) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.heightIn(min = 48.dp).width(maxOf(spec.size.width, 48.dp))
            .then(
                if (plain) Modifier.clearAndSetSemantics { }
                else Modifier.clip(shape).clickable(role = Role.Button, onClick = onClick).testTag(tag).clearAndSetSemantics {
                    contentDescription = "$name, ${spokenValue(v)}"
                    role = Role.Button
                    onClick(AppText(R.string.assets_change_value)) { onClick(); true }
                },
            ),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Box(
            Modifier.size(spec.size)
                .then(if (plain) Modifier else Modifier.clip(shape).background(colors.raised).border(1.dp, colors.lineStrong, shape))
                .padding(horizontal = CHIP_PAD_X, vertical = CHIP_PAD_Y),
            contentAlignment = Alignment.CenterEnd,
        ) { ChipValue(v, spec, dim || plain) }
    }
}

@Composable
private fun ChipValue(v: AssetDisplay.Value, spec: ChipSpec, dim: Boolean) {
    val mainInk = if (v.mainMuted || dim) colors.ink2 else colors.ink
    Column(horizontalAlignment = Alignment.End) {
        BasicText(v.main, style = T.body.copy(color = mainInk, textAlign = TextAlign.End, fontSize = spec.mainSp.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        v.sub?.let {
            BasicText(it, style = T.meta.copy(color = colors.ink2, textAlign = TextAlign.End, fontSize = spec.subSp.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
