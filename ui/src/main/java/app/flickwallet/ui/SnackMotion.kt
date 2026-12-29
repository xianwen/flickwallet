package app.flickwallet.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SNACK_RISE = 16.dp
private const val SNACK_ENTER_MS = 200
private const val SNACK_FADE_MS = 150

private val SnackEase = CubicBezierEasing(0.2f, 0f, 0f, 1f)

private object SnackFadeScale : MotionDurationScale {
    override val scaleFactor: Float get() = 1f
}

private class SnackHeld {
    var message: Any? = null
    var entry = 0
    var started = 0
}

@Stable
class SnackClearance {
    var height by mutableStateOf(0.dp)
        internal set
}

@Composable
fun rememberSnackClearance(): SnackClearance = remember { SnackClearance() }

@Composable
fun <T : Any> SnackSlot(
    message: T?,
    modifier: Modifier = Modifier,
    clipBelow: Dp = 0.dp,
    clearance: SnackClearance? = null,
    clearanceGap: Dp = 0.dp,
    content: @Composable (T) -> Unit,
) {
    val reduce = reduceMotion()
    val held = remember { SnackHeld() }
    val removals = remember { mutableIntStateOf(0) }
    removals.intValue
    if (message != null) {
        if (held.message == null) held.entry++
        held.message = message
    }
    val entry = held.entry
    val rise = remember(entry) { Animatable(if (reduce) 1f else 0f) }
    val alpha = remember(entry) { Animatable(0f) }
    val visible = message != null
    LaunchedEffect(visible, entry) {
        if (held.message == null) return@LaunchedEffect
        if (visible) {
            val fresh = held.started != entry
            held.started = entry
            coroutineScope {
                if (reduce) {
                    launch { rise.snapTo(1f) }
                    launch { withContext(SnackFadeScale) { alpha.animateTo(1f, tween(SNACK_FADE_MS, easing = LinearEasing)) } }
                } else if (fresh) {
                    launch { rise.animateTo(1f, tween(SNACK_ENTER_MS, easing = SnackEase)) }
                    launch { alpha.animateTo(1f, tween(SNACK_ENTER_MS, easing = SnackEase)) }
                } else {
                    if (rise.value < 1f) launch { rise.animateTo(1f, tween(SNACK_FADE_MS, easing = SnackEase)) }
                    launch { alpha.animateTo(1f, tween(SNACK_FADE_MS, easing = LinearEasing)) }
                }
            }
        } else {
            if (reduce) withContext(SnackFadeScale) { alpha.animateTo(0f, tween(SNACK_FADE_MS, easing = LinearEasing)) }
            else alpha.animateTo(0f, tween(SNACK_FADE_MS, easing = LinearEasing))
            held.message = null
            removals.intValue++
        }
    }
    val exiting = rememberUpdatedState(!visible)
    @Suppress("UNCHECKED_CAST")
    val drawn = (message ?: held.message) as T? ?: return
    if (clearance != null) DisposableEffect(clearance) { onDispose { clearance.height = 0.dp } }
    val density = LocalDensity.current
    Box(
        modifier.drawWithContent {
            clipRect(left = -size.width, top = -size.height, right = size.width * 2, bottom = size.height + clipBelow.toPx()) {
                this@drawWithContent.drawContent()
            }
        }.then(
            if (clearance != null) Modifier.onSizeChanged { clearance.height = with(density) { it.height.toDp() } + clearanceGap } else Modifier,
        ),
    ) {
        Box(
            Modifier
                .graphicsLayer {
                    translationY = (1f - rise.value) * SNACK_RISE.toPx()
                    this.alpha = alpha.value
                }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val past = (1f - rise.value) * SNACK_RISE.toPx() > clipBelow.toPx()
                            if (exiting.value || past) event.changes.forEach { it.consume() }
                        }
                    }
                }
                .then(if (!visible) Modifier.clearAndSetSemantics {} else Modifier),
        ) { content(drawn) }
    }
}
