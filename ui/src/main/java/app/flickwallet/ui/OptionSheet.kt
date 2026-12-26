package app.flickwallet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

@Composable
fun OptionSheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    val progress = remember { androidx.compose.animation.core.Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    val animated = remember { android.animation.ValueAnimator.areAnimatorsEnabled() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val ease = remember { androidx.compose.animation.core.CubicBezierEasing(0.2f, 0f, 0f, 1f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (animated) progress.animateTo(1f, androidx.compose.animation.core.tween(250, easing = ease))
        else kotlinx.coroutines.withContext(FixedScale) { progress.animateTo(1f, androidx.compose.animation.core.tween(150, easing = androidx.compose.animation.core.LinearEasing)) }
    }
    val close: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch {
                if (animated) progress.animateTo(0f, androidx.compose.animation.core.tween(200, easing = ease))
                else kotlinx.coroutines.withContext(FixedScale) { progress.animateTo(0f, androidx.compose.animation.core.tween(150, easing = androidx.compose.animation.core.LinearEasing)) }
                onClose()
            }
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = androidx.compose.ui.platform.LocalView.current
        val light = colors === LightColors
        androidx.compose.runtime.SideEffect {
            (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.let { w ->
                androidx.core.view.WindowCompat.getInsetsController(w, view).isAppearanceLightNavigationBars = light
                @Suppress("DEPRECATION")
                w.navigationBarColor = android.graphics.Color.TRANSPARENT
                if (android.os.Build.VERSION.SDK_INT >= 29) w.isNavigationBarContrastEnforced = false
                w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                w.setWindowAnimations(0)
            }
        }
        val shape = RoundedCornerShape(topStart = Shapes.sheet, topEnd = Shapes.sheet)
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { alpha = progress.value; compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha }
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(remember { MutableInteractionSource() }, null, onClick = close),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(Modifier.fillMaxSize().statusBarsPadding().padding(top = 72.dp), contentAlignment = Alignment.BottomCenter) {
                Column(
                    Modifier.fillMaxWidth()
                        .graphicsLayer {
                            if (animated) translationY = (1f - progress.value) * size.height else alpha = progress.value
                        }
                        .clip(shape).background(colors.raised).border(1.dp, colors.line, shape)
                        .clickable(remember { MutableInteractionSource() }, null) {}
                        .then(
                            if (closing) Modifier.clearAndSetSemantics { }.pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } } }
                            else Modifier.semantics { paneTitle = title },
                        ),
                ) {
                    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.width(32.dp).height(4.dp).clip(CircleShape).background(colors.handle.copy(alpha = colors.handle.alpha * 0.7f)))
                    }
                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 4.dp), contentAlignment = Alignment.Center) {
                        Txt(title, T.bodyMedium.copy(textAlign = TextAlign.Center), colors.ink, Modifier.padding(horizontal = 64.dp).semantics { heading() })
                        Box(
                            Modifier.align(Alignment.CenterEnd).padding(end = 8.dp).size(48.dp).clip(CircleShape)
                                .clickable(onClickLabel = "Close", role = Role.Button, onClick = close).semantics { contentDescription = "Close" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(36.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.07f)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Close, colors.ink, 20.dp)
                            }
                        }
                    }
                    Column(
                        Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()).selectableGroup()
                            .padding(top = 4.dp).navigationBarsPadding().padding(bottom = 16.dp),
                    ) { content(close) }
                }
            }
        }
    }
}

@Composable
fun SheetOption(
    selected: Boolean,
    onClick: () -> Unit,
    said: String,
    lead: (@Composable () -> Unit)? = null,
    text: @Composable RowScope.() -> Unit,
) {
    val c = colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .background(if (selected) c.accentText.copy(alpha = 0.07f) else Color.Transparent)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = said
                this.selected = selected
                role = Role.RadioButton
                onClick { onClick(); true }
            }
            .padding(start = Shapes.gutter, end = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (lead != null) {
            lead()
            Spacer(Modifier.width(12.dp))
        }
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, content = text)
        if (selected) {
            Spacer(Modifier.width(12.dp))
            Icon(Icons.Check, c.accentText, 24.dp)
        }
    }
}

private object FixedScale : androidx.compose.ui.MotionDurationScale {
    override val scaleFactor: Float get() = 1f
}
