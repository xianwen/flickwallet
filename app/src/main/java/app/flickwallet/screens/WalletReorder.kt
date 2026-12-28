package app.flickwallet.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.flickwallet.model.WalletSheet
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.colors

internal val GRIP_LEAD = 42.dp

private val GRIP_GLYPH_START = 12.5.dp

internal val GRIP_NAME_MIN = 16.dp

private val LIFT_INSET = 8.dp

internal class WalletGrip(val input: Modifier, val up: (() -> Unit)?, val down: (() -> Unit)?)

@Stable
internal class WalletDrag {
    var work by mutableStateOf<List<Long>?>(null)
    var held by mutableStateOf<Long?>(null)
        private set
    val offset = mutableFloatStateOf(0f)
    val heights = mutableStateMapOf<Long, Int>()
    var finger = 0f
        private set
    var visible = 0f
    var edge: DragReorder.Edge? = null
        private set
    private var before: List<Long> = emptyList()

    fun start(id: Long, order: List<Long>, finger: Float, zone: Float, arm: Float) {
        before = order
        work = order
        held = id
        offset.floatValue = 0f
        this.finger = finger
        edge = DragReorder.Edge(finger, visible, zone, arm)
    }

    fun moveBy(dy: Float) {
        if (held == null) return
        finger += dy
        edge?.at(finger)
        step(offset.floatValue + dy)
    }

    fun scrolled(by: Float) {
        if (held != null) step(offset.floatValue + by)
    }

    private fun step(y: Float) {
        val id = held ?: return
        val (w, rest) = DragReorder.settle(work ?: return, id, y, { heights[it] ?: 0 })
        work = w
        offset.floatValue = rest
    }

    fun end(): List<Long>? {
        val after = work
        held = null
        edge = null
        offset.floatValue = 0f
        return if (after == null || after == before) null.also { work = null } else after
    }

    fun cancel() {
        held = null
        edge = null
        offset.floatValue = 0f
        work = null
    }
}

private val LiftedCard = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val inset = with(density) { LIFT_INSET.toPx() }
        val r = with(density) { 12.dp.toPx() }
        return Outline.Rounded(RoundRect(inset, 0f, size.width - inset, size.height, CornerRadius(r)))
    }
}

@Composable
internal fun WalletList(
    items: List<WalletSheet.EditItem>,
    drag: WalletDrag,
    scroll: ScrollState,
    save: (List<Long>) -> Unit,
    content: @Composable (WalletSheet.EditItem, WalletGrip?) -> Unit,
) {
    val blocks = WalletSheet.walletBlocks(items)
    val order = blocks.mapNotNull { it.first }
    LaunchedEffect(order) {
        val w = drag.work ?: return@LaunchedEffect
        if (drag.held != null && drag.held !in order) drag.cancel()
        else if (drag.held == null && (w == order || w.toSet() != order.toSet())) drag.work = null
    }
    val now by rememberUpdatedState(order)
    val store by rememberUpdatedState(save)
    val density = LocalDensity.current
    val navBar = WindowInsets.navigationBars.getBottom(density)
    drag.visible = (scroll.viewportSize - navBar).toFloat().coerceAtLeast(0f)
    val zone = with(density) { DragReorder.ZONE_DP.dp.toPx() }
    val arm = with(density) { DragReorder.ARM_DP.dp.toPx() }
    val max = with(density) { DragReorder.MAX_DP_PER_S.dp.toPx() }
    val list = remember { arrayOfNulls<LayoutCoordinates>(1) }
    drag.held?.let { held ->
        LaunchedEffect(held) {
            var last = withFrameNanos { it }
            while (true) {
                val t = withFrameNanos { it }
                val dt = (t - last) / 1_000_000_000f
                last = t
                val e = drag.edge
                val v = DragReorder.speed(drag.finger, drag.visible, zone, max, e?.top ?: true, e?.bottom ?: true)
                if (v != 0f) {
                    val used = scroll.scrollBy(v * dt)
                    if (used != 0f) drag.scrolled(used)
                }
            }
        }
    }
    val shown = drag.work?.let { WalletSheet.arrange(blocks, it) } ?: blocks
    val grips = order.size >= 2
    Column(
        Modifier.fillMaxWidth().onGloballyPositioned { list[0] = it }
            .then(if (drag.held != null) Modifier.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { if (it.changedToDownIgnoreConsumed()) it.consume() }
                }
            } else Modifier),
    ) {
        shown.forEach { (id, block) ->
            key(id ?: "ungrouped") {
                val lifted = id != null && id == drag.held
                Column(
                    Modifier.fillMaxWidth()
                        .onSizeChanged { if (id != null) drag.heights[id] = it.height }
                        .then(
                            if (lifted) Modifier.zIndex(2f)
                                .graphicsLayer { translationY = drag.offset.floatValue; shadowElevation = 8.dp.toPx(); shape = LiftedCard; clip = true }
                                .background(colors.raised, LiftedCard)
                            else Modifier,
                        ),
                ) {
                    val grip = if (!grips || id == null) null else {
                        val at = remember { arrayOfNulls<LayoutCoordinates>(1) }
                        val i = order.indexOf(id)
                        val move: (Int) -> Unit = { by -> DragReorder.swap(now, id, by).takeIf { it != now }?.let { drag.work = it; store(it) } }
                        WalletGrip(
                            input = Modifier.onGloballyPositioned { at[0] = it }.pointerInput(id) {
                                detectVerticalDragGestures(
                                    onDragStart = { down ->
                                        val g = at[0]
                                        val l = list[0]
                                        val y = if (g != null && l != null && g.isAttached && l.isAttached) l.localPositionOf(g, down).y - scroll.value else 0f
                                        drag.start(id, now, y, zone, arm)
                                    },
                                    onDragEnd = { drag.end()?.let(store) },
                                    onDragCancel = { drag.cancel() },
                                ) { change, dy -> change.consume(); drag.moveBy(dy) }
                            },
                            up = if (i > 0) ({ move(-1) }) else null,
                            down = if (i in 0 until order.lastIndex) ({ move(1) }) else null,
                        )
                    }
                    block.forEach { item -> key(item.key) { content(item, if (item is WalletSheet.EditItem.Header) grip else null) } }
                }
            }
        }
    }
}

@Composable
internal fun GripLead(grip: WalletGrip, tag: String) {
    Box(
        Modifier.layout { m, _ ->
            val target = 48.dp.roundToPx()
            val p = m.measure(Constraints.fixed(target, target))
            layout(GRIP_LEAD.roundToPx(), 0) { p.place(0, -target / 2) }
        },
    ) {
        Box(
            Modifier.size(48.dp).systemGestureExclusion().then(grip.input).testTag(tag).clearAndSetSemantics { },
            contentAlignment = Alignment.CenterStart,
        ) { Icon(Icons.Grip, colors.ink2, 24.dp, Modifier.padding(start = GRIP_GLYPH_START)) }
    }
}
