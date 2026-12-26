package app.flickwallet.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import app.flickwallet.ui.colors
import app.flickwallet.ui.reduceMotion

internal val PULL_THRESHOLD = 80.dp

private val PULL_DISC = 40.dp
private val PULL_REST = 16.dp

const val PULL_INDICATOR = "pull-indicator"

@Composable
fun PullRefreshBox(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busyDisc: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val thresholdPx = with(density) { PULL_THRESHOLD.toPx() }
    val scope = rememberCoroutineScope()
    var pulled by remember { mutableFloatStateOf(0f) }
    var settle by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var released by remember { mutableStateOf(false) }
    LaunchedEffect(refreshing) { if (refreshing) released = false }
    LaunchedEffect(released) {
        if (released) {
            kotlinx.coroutines.delay(1_000)
            released = false
        }
    }
    val canPull by rememberUpdatedState(enabled && !refreshing)
    val refresh by rememberUpdatedState(onRefresh)
    val connection = remember(thresholdPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y >= 0f || pulled <= 0f) return Offset.Zero
                settle?.cancel()
                val take = maxOf(available.y, -pulled)
                pulled += take
                return Offset(0f, take)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y <= 0f || !canPull) return Offset.Zero
                settle?.cancel()
                pulled += available.y
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                val was = pulled
                if (was <= 0f) return Velocity.Zero
                if (was >= thresholdPx && canPull) {
                    released = true
                    refresh()
                }
                settle = scope.launch { androidx.compose.animation.core.animate(was, 0f) { v, _ -> pulled = v } }
                return available
            }
        }
    }
    val showing by remember { androidx.compose.runtime.derivedStateOf { pulled > 0f } }
    Box(modifier.clipToBounds().nestedScroll(connection)) {
        content()
        val busy = refreshing || released
        if (busyDisc && (busy || showing)) PullIndicator({ (pulled / thresholdPx).coerceIn(0f, 1.5f) }, busy, Modifier.align(Alignment.TopCenter))
        else if (!busyDisc && showing && !busy) PullIndicator({ (pulled / thresholdPx).coerceIn(0f, 1.5f) }, false, Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun PullIndicator(drag: () -> Float, busy: Boolean, modifier: Modifier) {
    val density = LocalDensity.current
    val disc = with(density) { PULL_DISC.toPx() }
    val rest = with(density) { PULL_REST.toPx() }
    val spin = remember { mutableFloatStateOf(0f) }
    val reduce = reduceMotion()
    if (busy && !reduce) {
        LaunchedEffect(Unit) {
            val start = withInfiniteAnimationFrameNanos { it }
            while (true) withInfiniteAnimationFrameNanos { t -> spin.floatValue = ((t - start) / 1_000_000L % 1_000L) * 0.36f }
        }
    }
    val arc = colors.accentText
    val bg = colors.raised
    Box(
        modifier
            .graphicsLayer {
                val d = drag()
                translationY = if (busy) rest else -disc + (disc + rest) * d
                alpha = if (busy) 1f else d.coerceAtMost(1f)
            }
            .size(PULL_DISC)
            .shadow(6.dp, CircleShape)
            .clip(CircleShape)
            .background(bg)
            .testTag(PULL_INDICATOR)
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(24.dp).graphicsLayer { rotationZ = if (busy) spin.floatValue else drag() * 270f }) {
            val w = 2.5.dp.toPx()
            val sweep = if (busy) 270f else 270f * drag().coerceAtMost(1f)
            drawArc(arc, -90f, sweep, false, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), style = Stroke(w, cap = StrokeCap.Round))
        }
    }
}
