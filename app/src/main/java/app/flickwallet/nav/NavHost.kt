package app.flickwallet.nav

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import app.flickwallet.ui.LocalLeaving
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry

object RowOrigins {
    private val map = HashMap<Long, Float>()
    fun put(id: Long, y: Float) { map[id] = y }
    fun of(id: Long): Float? = map[id]
    fun remove(id: Long) { map.remove(id) }
}

private val EmphDecel = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
private val StdDecel = CubicBezierEasing(0f, 0f, 0f, 1f)

@Composable
fun NavHost(nav: Nav, onIdle: (Boolean) -> Unit, content: @Composable (Route) -> Unit) {
    DisposableEffect(nav) {
        nav.animationsOn = { ValueAnimator.areAnimatorsEnabled() }
        onDispose { }
    }
    val tr = nav.transition
    val holder = rememberSaveableStateHolder()
    val known = remember { HashSet<String>() }
    val composedAt = remember { tr.id }
    val animate = tr.id > composedAt && !tr.done && tr.motion.ms > 0 && tr.from != null && ValueAnimator.areAnimatorsEnabled()
    val progress = remember(tr.id) { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(tr.id) {
        nav.drawn(tr.id)
        if (animate) progress.animateTo(1f, tween(tr.motion.ms, easing = LinearEasing))
        nav.transitionDone(tr.id)
    }
    LaunchedEffect(tr.id, tr.done) {
        if (!tr.done && tr.motion.ms > 0) { onIdle(false); return@LaunchedEffect }
        withFrameNanos { }
        withFrameNanos { }
        onIdle(true)
    }
    LaunchedEffect(tr.id, tr.done) {
        if (!tr.done) return@LaunchedEffect
        val live = nav.stack.map(::routeKey).toSet()
        known.filter { it !in live }.forEach { holder.removeState(it); known.remove(it) }
    }
    val leaving = if (animate) tr.from?.takeIf { !it.phrase && routeKey(it) != routeKey(nav.top) } else null
    val leavingOnTop = tr.motion == Motion.SHRINK || tr.motion == Motion.AXIS_BACK
    val top = nav.top
    val layers = when {
        leaving == null -> listOf(top to false)
        leavingOnTop -> listOf(top to false, leaving to true)
        else -> listOf(leaving to true, top to false)
    }
    val slidePx = with(LocalDensity.current) { 30.dp.toPx() }
    val originId = (if (tr.motion == Motion.SHRINK) tr.from else tr.to).let { (it as? Route.TxDetail)?.id }
    Box(Modifier.fillMaxSize()) {
        for ((route, isLeaving) in layers) {
            val k = routeKey(route)
            known += k
            key(k) {
                Box(
                    Modifier.fillMaxSize()
                        .graphicsLayer { motion(tr.motion, progress.value, isLeaving, originId?.let(RowOrigins::of), slidePx) }
                        .then(if (isLeaving) LeavingModifier else Modifier.testTag(ScreenTags.of(route))),
                ) {
                    CompositionLocalProvider(LocalLeaving provides isLeaving) {
                        if (route.phrase) CompositionLocalProvider(LocalSaveableStateRegistry provides null) { content(route) }
                        else holder.SaveableStateProvider(k) { content(route) }
                    }
                }
            }
        }
    }
}

object ScreenTags {
    const val LOCKED = "screen:Locked"

    fun of(route: Route): String = of(route.javaClass)

    fun of(kind: Class<out Route>): String = "screen:" + kind.simpleName

    fun isScreen(tag: String?): Boolean = tag?.startsWith("screen:") == true
}

private val LeavingModifier = Modifier
    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.forEach { it.consume() } } }
    .clearAndSetSemantics { }

private fun part(t: Float, total: Int, window: Int) = (t * total / window).coerceIn(0f, 1f)

private fun GraphicsLayerScope.motion(m: Motion, t: Float, leaving: Boolean, originY: Float?, slide: Float) {
    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
    if (t >= 1f) {
        if (leaving) alpha = 0f
        return
    }
    val origin = TransformOrigin(0.5f, if (originY != null && size.height > 0f) (originY / size.height).coerceIn(0f, 1f) else 0.5f)
    when (m) {
        Motion.GROW -> if (!leaving) {
            alpha = part(t, 250, 50)
            val s = 0.92f + 0.08f * EmphDecel.transform(t)
            scaleX = s; scaleY = s; transformOrigin = origin
        }
        Motion.SHRINK -> if (leaving) {
            alpha = 1f - t
            val s = 1f - 0.08f * StdDecel.transform(t)
            scaleX = s; scaleY = s; transformOrigin = origin
        }
        Motion.AXIS_FORWARD -> if (leaving) {
            translationX = -slide * EmphDecel.transform(t); alpha = 1f - part(t, 250, 60)
        } else {
            translationX = slide * (1f - EmphDecel.transform(t)); alpha = part(t, 250, 120)
        }
        Motion.AXIS_BACK -> if (leaving) {
            translationX = slide * StdDecel.transform(t); alpha = 1f - part(t, 200, 60)
        } else {
            translationX = -slide * (1f - StdDecel.transform(t)); alpha = part(t, 200, 120)
        }
        Motion.FADE_IN -> if (leaving) {
            alpha = 1f - part(t, 200, 70)
        } else {
            alpha = part(t, 200, 130)
            val s = 0.92f + 0.08f * EmphDecel.transform(t)
            scaleX = s; scaleY = s
        }
        Motion.FADE_BACK -> if (leaving) {
            alpha = 1f - part(t, 150, 50)
        } else {
            alpha = part(t, 150, 100)
            val s = 0.92f + 0.08f * StdDecel.transform(t)
            scaleX = s; scaleY = s
        }
        Motion.CUT, Motion.NONE -> Unit
    }
}

@Composable
fun <T : Any> rememberLast(value: T?): T? {
    val last = remember { arrayOfNulls<Any>(1) }
    if (value != null) last[0] = value
    @Suppress("UNCHECKED_CAST")
    return last[0] as T?
}
