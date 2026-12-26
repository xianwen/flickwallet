package app.flickwallet.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

val LocalReduceMotion = staticCompositionLocalOf<Boolean?> { null }

@Composable
fun reduceMotion(): Boolean {
    LocalReduceMotion.current?.let { return it }
    val scale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    return scale == 0f
}

@Composable
fun LoadingArc(modifier: Modifier = Modifier, onStep: (() -> Unit)? = null, boxSize: Dp = 16.dp, stroke: Dp = 2.dp) {
    var visible by remember { mutableStateOf(false) }
    val reduce = reduceMotion()
    val angle = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val c = colors.ink2
    if (visible && !reduce) {
        LaunchedEffect(Unit) {
            val start = withInfiniteAnimationFrameNanos { it }
            while (true) {
                withInfiniteAnimationFrameNanos { t -> angle.floatValue = ((t - start) / 1_000_000L % 1_000L) * 0.36f }
                onStep?.invoke()
                delay(ARC_STEP_MS)
            }
        }
    }
    Box(
        modifier.size(boxSize).testTag(LOADING_ARC).clearAndSetSemantics { }
            .onVisibilityChanged(minDurationMs = 0, minFractionVisible = 0.01f) { visible = it },
    ) {
        Canvas(Modifier.fillMaxSize().graphicsLayer { rotationZ = angle.floatValue }) {
            val w = stroke.toPx()
            val inset = w / 2
            drawArc(c, -90f, 270f, false, Offset(inset, inset), Size(size.width - 2 * inset, size.height - 2 * inset), style = Stroke(w, cap = StrokeCap.Round))
        }
    }
}

const val ARC_FPS = 30

const val ARC_STEP_MS = 1_000L / ARC_FPS + 1

const val LOADING_ARC = "loading-arc"
