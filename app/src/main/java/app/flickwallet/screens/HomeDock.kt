package app.flickwallet.screens

import app.flickwallet.R
import app.flickwallet.model.AppText
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import app.flickwallet.ui.ButtonAction
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.SnackSlot
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.ui.DarkColors

object DockTags {
    const val SEND = "home-send"
    const val RECEIVE = "home-receive"
    const val WATCH_ONLY = "home-watch-only"
    const val SNACK = "home-snack"
    const val SNACK_ACTION = "home-snack-action"
    const val CONFIRMED = "confirmed-snack"
    const val FADE = "home-pill-fade"
}

internal data class PillShadow(val dy: Dp, val blur: Dp, val color: Color)

internal data class PillLook(val fill: Color, val pressed: Color, val rim: Color, val rimWidth: Dp, val ink: Color, val arrow: Color, val shadows: List<PillShadow>)

internal object PillLooks {
    val send = PillLook(
        fill = Color(0xFF1F2831), pressed = Color(0xFF26313D), rim = Color(0x80BED4EE), rimWidth = 0.5.dp,
        ink = Color(0xFFEEF2F5), arrow = MINT,
        shadows = listOf(PillShadow(1.dp, 2.dp, Color(0x66000000)), PillShadow(10.dp, 28.dp, Color(0x8002080E))),
    )
    val receive = PillLook(
        fill = Color(0xFF1B232B), pressed = Color(0xFF1F2831), rim = Color(0x33A0B9D7), rimWidth = 0.5.dp,
        ink = Color(0xFFEEF2F5), arrow = Color(0xFFEEF2F5),
        shadows = listOf(PillShadow(4.dp, 12.dp, Color(0x42000000))),
    )
    val off = PillLook(
        fill = Color(0xFF131A20), pressed = Color(0xFF131A20), rim = Color(0x0FFFFFFF), rimWidth = 1.dp,
        ink = Color(0xFF8A959E), arrow = Color(0xFF8A959E), shadows = emptyList(),
    )
}

internal val PILL_H = 54.dp
internal val PILL_GAP = 12.dp
internal val PILL_PAD = 16.dp
internal val PILL_MAX_W = 200.dp
internal val PILL_CLEAR = 72.dp

internal data class DockFit(val pillW: Int, val stacked: Boolean)

internal fun dockFit(w: Int, axis: Int, gap: Int, maxW: Int, natural: List<Int>): DockFit {
    val avail = (w - 2 * axis).coerceAtLeast(0)
    val each = minOf((avail - gap) / 2, maxW).coerceAtLeast(0)
    val stacked = (natural.maxOrNull() ?: 0) > each
    return DockFit(if (stacked) avail else each, stacked)
}

internal data class DockPlace(val pillsTop: Int, val pillsBottom: Int, val stacked: Boolean)

internal fun pillsBottom(height: Int, navInset: Int, threeButton: Boolean, promptCardTop: Int?, gesture: Int, button: Int, aboveCard: Int): Int =
    if (promptCardTop != null) promptCardTop - aboveCard else height - navInset - if (threeButton) button else gesture

internal fun shadowRadius(blurPx: Float): Float = ((blurPx / 2f - 0.5f) / 0.57735f).coerceAtLeast(0.01f)

@Composable
internal fun HomeDock(
    endPad: MutableIntState,
    sendEnabled: Boolean,
    sendReason: String?,
    receiveEnabled: Boolean,
    onSend: () -> Unit,
    onSendOff: () -> Unit,
    onReceive: () -> Unit,
    snack: String?,
    onSnack: () -> Unit,
    modifier: Modifier = Modifier,
    snackAction: SnackAction? = null,
    snackTag: String? = null,
    prompt: (@Composable () -> Unit)?,
    watchOnly: Boolean = false,
    fadeAbove: androidx.compose.ui.unit.Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    val page = colors.bgBottom
    val density = LocalDensity.current
    val nav = WindowInsets.navigationBars.getBottom(density)
    val dockHeight = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    Layout(
        contents = listOf(
            content,
            {
                Box(
                    Modifier.testTag(DockTags.FADE).drawBehind {
                        drawRect(if (fadeAbove > 0.dp) leadFade(page, fadeAbove.toPx(), size.height) else pillFade(page, dockHeight.floatValue, size.height))
                    },
                )
            },
            {
                if (watchOnly) WatchLabel()
                else Pill(AppText(R.string.send_title), Icons.SendE1, if (sendEnabled) PillLooks.send else PillLooks.off, DockTags.SEND,
                    ButtonAction.of(sendEnabled, onSend, sendReason, sendReason?.let { onSendOff }))
                Pill(AppText(R.string.receive), Icons.ReceiveE1, if (receiveEnabled) PillLooks.receive else PillLooks.off, DockTags.RECEIVE,
                    ButtonAction.of(receiveEnabled, onReceive))
            },
            { SnackSlot(snack?.let { Triple(it, snackAction, snackTag) }, clipBelow = 8.dp) { (text, action, tag) -> HomeSnack(text, onSnack, action, tag) } },
            { if (prompt != null) prompt() },
        ),
        modifier = modifier,
    ) { (pager, fade, pills, snacks, prompts), c ->
        val w = c.maxWidth
        val h = c.maxHeight
        val exact = c.copy(minWidth = w, maxWidth = w, minHeight = h, maxHeight = h)
        val loose = c.copy(minWidth = 0, minHeight = 0)
        val pg = pager.map { it.measure(exact) }
        val pr = prompts.map { it.measure(loose.copy(minWidth = w)) }.firstOrNull()?.takeIf { it.height > 0 }
        val promptTop = pr?.let { h - it.height }
        val cardTop = promptTop?.plus(8.dp.roundToPx())
        val bottom = pillsBottom(h, nav, nav >= 40.dp.roundToPx(), cardTop, 16.dp.roundToPx(), 12.dp.roundToPx(), 12.dp.roundToPx())
        val gap = PILL_GAP.roundToPx()
        val natural = pills.map { it.maxIntrinsicWidth(PILL_H.roundToPx()) }
        val fit = dockFit(w, Shapes.homeAxis.roundToPx(), gap, PILL_MAX_W.roundToPx(), natural)
        val stacked = fit.stacked
        val placed = pills.map { it.measure(loose.copy(minWidth = fit.pillW, maxWidth = fit.pillW)) }
        val dockH = if (stacked) placed.sumOf { it.height } + gap * (placed.size - 1).coerceAtLeast(0) else placed.maxOfOrNull { it.height } ?: 0
        val top = bottom - dockH
        val fadeTop = (top - fadeAbove.roundToPx()).coerceIn(0, h)
        val fd = fade.map { it.measure(loose.copy(minWidth = w, maxWidth = w, minHeight = h - fadeTop, maxHeight = h - fadeTop)) }
        val sn = snacks.map { it.measure(loose.copy(minWidth = w, maxWidth = w)) }.firstOrNull()?.takeIf { it.height > 0 }
        endPad.intValue = h - top + PILL_CLEAR.roundToPx() + (sn?.height ?: 0)
        layout(w, h) {
            if (dockHeight.floatValue != dockH.toFloat()) dockHeight.floatValue = dockH.toFloat()
            pg.forEach { it.place(0, 0) }
            fd.forEach { it.place(0, fadeTop) }
            if (stacked) {
                var y = top
                placed.forEach { it.place((w - it.width) / 2, y); y += it.height + gap }
            } else {
                val total = placed.sumOf { it.width } + gap * (placed.size - 1).coerceAtLeast(0)
                var x = (w - total) / 2
                placed.forEach { it.place(x, top + (dockH - it.height) / 2); x += it.width + gap }
            }
            sn?.place(0, top - 8.dp.roundToPx() - sn.height)
            pr?.place(0, h - pr.height)
        }
    }
}

internal fun pillFade(page: Color, dockH: Float, height: Float): Brush {
    fun at(y: Float) = (y / height).coerceIn(0f, 1f)
    return Brush.verticalGradient(
        0f to page.copy(alpha = 0f),
        at(dockH / 2f) to page,
        1f to page,
        startY = 0f, endY = height,
    )
}

internal fun leadFade(page: Color, lead: Float, height: Float): Brush {
    val solid = (lead / height).coerceIn(0f, 1f)
    return Brush.verticalGradient(0f to page.copy(alpha = 0f), solid to page, 1f to page, startY = 0f, endY = height)
}

@Composable
private fun Pill(text: String, icon: ImageVector, look: PillLook, tag: String, action: ButtonAction) {
    val words = app.flickwallet.ui.LocalUiWords.current
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val shadowPaint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val off = action as? ButtonAction.Disabled
    val current by androidx.compose.runtime.rememberUpdatedState(action)
    val tap: () -> Unit = remember {
        {
            when (val now = current) {
                is ButtonAction.Ready -> now.run()
                is ButtonAction.Disabled -> now.explain?.invoke()
            }
        }
    }
    Row(
        Modifier.heightIn(min = PILL_H)
            .then(if (look.shadows.isEmpty()) Modifier else Modifier.drawBehind {
                val r = size.height / 2f
                drawIntoCanvas { canvas ->
                    val native = canvas.nativeCanvas
                    look.shadows.forEach { s ->
                        shadowPaint.color = look.fill.toArgb()
                        shadowPaint.setShadowLayer(shadowRadius(s.blur.toPx()), 0f, s.dy.toPx(), s.color.toArgb())
                        native.drawRoundRect(0f, 0f, size.width, size.height, r, r, shadowPaint)
                    }
                    shadowPaint.clearShadowLayer()
                }
            })
            .clip(CircleShape)
            .background(if (pressed && action.enabled) look.pressed else look.fill)
            .border(look.rimWidth, look.rim, CircleShape)
            .testTag(tag)
            .clickable(press, androidx.compose.foundation.LocalIndication.current, role = Role.Button, onClick = tap)
            .clearAndSetSemantics {
                this.text = androidx.compose.ui.text.AnnotatedString(text)
                role = Role.Button
                if (off != null) stateDescription = words.disabled(off.reason)
                if (!action.enabled) disabled()
                onClick { tap(); current.enabled }
            }
            .padding(horizontal = PILL_PAD),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, look.arrow, 18.dp)
        Spacer(Modifier.width(8.dp))
        Txt(text, T.ui.copy(fontWeight = FontWeight.SemiBold), look.ink, maxLines = 1)
    }
}

@Composable
private fun WatchLabel() {
    Row(
        Modifier.heightIn(min = PILL_H).testTag(DockTags.WATCH_ONLY).padding(horizontal = PILL_PAD),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Eye, colors.ink2, 20.dp)
        Spacer(Modifier.width(8.dp))
        Txt(AppText(R.string.watch_only), T.ui.copy(fontWeight = FontWeight.SemiBold), colors.ink2, maxLines = 1)
    }
}

@Composable
private fun HomeSnack(text: String, onTap: () -> Unit, action: SnackAction? = null, tag: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Shapes.homeAxis).heightIn(min = if (action != null) 52.dp else 48.dp).clip(RoundedCornerShape(12.dp))
            .background(colors.snackBg).border(1.dp, Color(0x4D6B7782), RoundedCornerShape(12.dp))
            .testTag(DockTags.SNACK)
            .clickable(onClick = onTap)
            .padding(start = 16.dp, end = if (action != null) 4.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(text, T.uiRegular, colors.snackInk, Modifier.weight(1f).padding(vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }.let { if (tag != null) it.testTag(tag) else it })
        if (action != null) {
            Box(
                Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = action.onClick).testTag(DockTags.SNACK_ACTION)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) { Txt(action.label, T.ui.copy(fontWeight = FontWeight.SemiBold), DarkColors.accentText) }
        }
    }
}

@Composable
internal fun ConfirmedSnack(text: String, onTap: () -> Unit) = HomeSnack(text, onTap, tag = DockTags.CONFIRMED)

internal class SnackAction(val label: String, val onClick: () -> Unit)
