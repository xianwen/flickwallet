package app.flickwallet.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

const val VALUE_FADE_MS = 200

@Composable
fun Modifier.fadeInOnChange(value: Any?, onAlpha: ((Float) -> Unit)? = null): Modifier {
    val reduce = reduceMotion()
    val last = remember { arrayOf(value) }
    val gen = remember { intArrayOf(0) }
    if (last[0] != value) {
        last[0] = value
        if (!reduce) gen[0]++
    }
    val alpha = remember(gen[0]) { Animatable(if (gen[0] == 0) 1f else 0f) }
    LaunchedEffect(alpha) {
        if (alpha.value < 1f) alpha.animateTo(1f, tween(VALUE_FADE_MS, easing = LinearOutSlowInEasing))
    }
    if (onAlpha != null) {
        val current = rememberUpdatedState(alpha)
        LaunchedEffect(Unit) { snapshotFlow { current.value.value }.collect { onAlpha(it) } }
    }
    return graphicsLayer { this.alpha = alpha.value }
}
