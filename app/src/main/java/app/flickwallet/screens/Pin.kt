package app.flickwallet.screens

import android.animation.ValueAnimator
import android.app.Activity
import android.content.ClipboardManager
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.flickwallet.core.WalletSecret
import app.flickwallet.core.security.PinLimiter
import app.flickwallet.core.security.PinVault
import app.flickwallet.core.security.VaultKey
import app.flickwallet.model.AppModel
import app.flickwallet.model.PadKind
import app.flickwallet.model.PadRequest
import app.flickwallet.model.PhraseMask
import app.flickwallet.ui.FlickTextField
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Heading
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.LinkButton
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.Screen
import app.flickwallet.ui.SecondaryButton
import app.flickwallet.ui.Section
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.ui.fieldBox

import app.flickwallet.model.DebugEndpoints
import app.flickwallet.model.KeyGate
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
object PinText {
    const val SET = "Set PIN"
    const val CONFIRM = "Confirm PIN"
    const val WEAK = "Too easy to guess"
    const val MISMATCH = "PINs don't match"
    const val ENTER = "Enter PIN"

    const val ENTER_OLD = "Enter old PIN"
    const val WRONG = "Wrong PIN"
    const val WRONG_LAST_FREE = "Wrong PIN. 1 try before a wait"
    const val FORGOT = "Forgot PIN?"
    const val CHECK = "Check your PIN"
    const val SKIP = "Skip"
    const val STORAGE = "Can't check PIN. Free up storage."
    const val UNUSABLE = "Can't check PIN"
    const val UNLOCK_TITLE = "Unlock Flick Wallet"
    const val USE_PIN = "Use Flick PIN"
    const val PHRASE = "Enter your phrase"
    const val USE_OLD = "Use old PIN"

    const val NOT_RESET = "PIN not reset. Try Forgot PIN again."

    fun wait(ms: Long): String {
        val s = (ms + 999) / 1000
        if (s < 3600) return "Try again in ${s / 60}:${"%02d".format(s % 60)}"
        return "Try again in ${(s + 3599) / 3600} h"
    }

    fun wrong(count: Int): String = if (count == PinLimiter.FREE - 1) WRONG_LAST_FREE else WRONG

    fun sheetTitle(req: PadRequest): Pair<String, String?> {
        if (req.kind == PadKind.UNLOCK) return UNLOCK_TITLE to null
        val line = req.line
        if (req.kind == PadKind.SEND && line != null && " to " in line) {
            return "Send ${line.substringBefore(" to ")}" to "to ${line.substringAfter(" to ")}"
        }
        return req.title to null
    }
}

object PinTags {
    const val PAD = "pin-pad"
    fun key(d: Int) = "pin-key-$d"
    const val BACKSPACE = "pin-backspace"
    const val FINGERPRINT = "pin-fingerprint"
    const val DOTS = "pin-dots"
}

internal object PinHaptics {
    const val TAP = HapticFeedbackConstants.KEYBOARD_TAP
    const val CLEAR = HapticFeedbackConstants.LONG_PRESS
    const val REJECT = HapticFeedbackConstants.REJECT
    const val CONFIRM = HapticFeedbackConstants.CONFIRM

    fun tap(view: View) = view.performHapticFeedback(TAP)
    fun clear(view: View) = view.performHapticFeedback(CLEAR)
    fun reject(view: View) = view.performHapticFeedback(REJECT)

    fun confirm(view: View) = view.performHapticFeedback(CONFIRM)
}

internal data class PadSize(val compact: Boolean, val hideLock: Boolean) {
    val circle: Dp get() = if (compact) 72.dp else 80.dp
    val cellWidth: Dp get() = if (compact) 96.dp else 104.dp
    val cellHeight: Dp get() = if (compact) 84.dp else 96.dp

    val bottomCellHeight: Dp get() = if (compact) 78.dp else 88.dp
    val padGap: Dp get() = if (compact) 18.dp else 16.dp

    companion object {
        fun of(availableDp: Float, fontScale: Float): PadSize {
            val x = 52f * (fontScale - 1f)
            return PadSize(compact = availableDp < 660f + x, hideLock = availableDp < 616f + x)
        }
    }
}

internal fun shakeOffsetAt(ms: Float): Float {
    val times = SHAKE_TIMES
    val values = SHAKE_VALUES
    if (ms <= 0f) return 0f
    if (ms >= times.last()) return 0f
    val i = times.indexOfLast { it <= ms }
    val f = (ms - times[i]) / (times[i + 1] - times[i])
    return values[i] + (values[i + 1] - values[i]) * f
}

internal const val SHAKE_MS = 300
private val SHAKE_TIMES = floatArrayOf(0f, 25f, 75f, 125f, 175f, 225f, 275f, 300f)
private val SHAKE_VALUES = floatArrayOf(0f, -8f, 8f, -8f, 8f, -8f, 8f, 0f)

private fun animationsOn(): Boolean = ValueAnimator.areAnimatorsEnabled()

@Composable
private fun Dots(entered: Int, error: Boolean, shaking: Boolean, shakeX: Float) {
    val pulse = remember { Animatable(1f) }
    var pulseAt by remember { mutableIntStateOf(-1) }
    var last by remember { mutableIntStateOf(entered) }
    LaunchedEffect(entered) {
        val grew = entered > last && entered in 1..6
        last = entered
        if (!grew || !animationsOn()) return@LaunchedEffect
        pulseAt = entered - 1
        pulse.snapTo(1f)
        pulse.animateTo(1.25f, tween(60, easing = FastOutSlowInEasing))
        pulse.animateTo(1f, tween(60, easing = FastOutSlowInEasing))
    }
    Row(
        Modifier.testTag(PinTags.DOTS).clearAndSetSemantics { contentDescription = "$entered of 6 entered" }
            .graphicsLayer { translationX = shakeX.dp.toPx() },
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        repeat(6) { i ->
            val look = when {
                shaking -> Modifier.background(colors.danger)
                i < entered -> Modifier.background(colors.ink)
                else -> Modifier.border(1.5.dp, if (error) colors.danger else colors.ink2, CircleShape)
            }
            val scale = if (i == pulseAt) pulse.value else 1f
            Box(Modifier.size(16.dp).graphicsLayer { scaleX = scale; scaleY = scale }.clip(CircleShape).then(look))
        }
    }
}

@Composable
private fun StepDots(step: Int) {
    Row(
        Modifier.height(8.dp).clearAndSetSemantics { contentDescription = "Step $step of 2" },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (s in 1..2) {
            val look = if (s == step) Modifier.background(colors.accentText) else Modifier.border(1.5.dp, colors.ink3, CircleShape)
            Box(Modifier.size(8.dp).clip(CircleShape).then(look))
        }
    }
}

@Composable
private fun KeyCell(
    size: PadSize,
    bottomRow: Boolean,
    label: String,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
    input: Modifier,
    fill: Boolean,
    clearAll: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier.size(size.cellWidth, if (bottomRow) size.bottomCellHeight else size.cellHeight)
            .testTag(tag)
            .then(input)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                if (enabled) {
                    onClick { onClick(); true }
                    if (clearAll != null) customActions = listOf(CustomAccessibilityAction("Clear all") { clearAll(); true })
                } else {
                    disabled()
                }
            },
        contentAlignment = if (bottomRow) Alignment.BottomCenter else Alignment.Center,
    ) {
        Box(
            Modifier.size(size.circle).then(if (fill) Modifier.clip(CircleShape).background(colors.mutedBg) else Modifier),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

private fun Modifier.onTouchDown(onDown: () -> Unit, onLongPress: (() -> Unit)? = null): Modifier =
    pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false).consume()
            onDown()
            if (onLongPress == null) {
                untilLifted(onDown)
            } else if (withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { untilLifted(onDown) } == null) {
                onLongPress()
                untilLifted(onDown)
            }
        }
    }

private suspend fun AwaitPointerEventScope.untilLifted(onDown: () -> Unit): Boolean {
    while (true) {
        val event = awaitPointerEvent()
        event.changes.forEach { if (it.changedToDownIgnoreConsumed()) { it.consume(); onDown() } }
        if (event.changes.none { it.pressed }) return true
    }
}

@Composable
internal fun PinPad(
    pane: String,
    heading: String,
    entered: Int,
    onDigit: (Int) -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit,
    line: String? = null,
    message: String? = null,
    messageIsError: Boolean = true,
    dotsError: Boolean = false,
    rejects: Int = 0,
    links: List<Pair<String, () -> Unit>> = emptyList(),
    digitsOn: Boolean = true,
    onFingerprint: (() -> Unit)? = null,
    fingerprintLabel: String = "Fingerprint",
    lockCircle: Boolean = false,
    step: Int? = null,
    topTitle: String? = null,
    onBack: (() -> Unit)? = null,
    onSystemBack: (() -> Unit)? = null,
) {
    val view = LocalView.current
    val config = LocalConfiguration.current
    val density = LocalDensity.current
    val size = rememberPadSize()

    var shaking by remember { mutableStateOf(false) }
    var shakeX by remember { mutableFloatStateOf(0f) }
    val showShake by rememberUpdatedState(dotsError)
    LaunchedEffect(rejects) {
        if (rejects == 0) return@LaunchedEffect
        PinHaptics.reject(view)
        if (!showShake || !animationsOn()) return@LaunchedEffect
        shaking = true
        try {
            animate(0f, SHAKE_MS.toFloat(), animationSpec = tween(SHAKE_MS, easing = LinearEasing)) { t, _ -> shakeX = shakeOffsetAt(t) }
        } finally {
            shakeX = 0f
            shaking = false
        }
    }

    val keysOn = digitsOn && !shaking
    val canDelete = keysOn && entered > 0
    val latest by rememberUpdatedState(Triple(keysOn, canDelete, entered < 6))
    val digit by rememberUpdatedState(onDigit)
    val back by rememberUpdatedState(onBackspace)
    val clear by rememberUpdatedState(onClear)
    fun press(d: Int) {
        if (!latest.first || !latest.third) return
        PinHaptics.tap(view)
        digit(d)
    }
    fun delete() {
        if (!latest.second) return
        PinHaptics.tap(view)
        back()
    }
    fun clearAll() {
        if (!latest.second) return
        PinHaptics.clear(view)
        clear()
    }

    val center = TextAlign.Center
    val showLock = lockCircle && !size.hideLock
    Screen(pane = pane, title = topTitle, onBack = onBack, onSystemBack = onSystemBack, scroll = false, gradient = lockCircle) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val room = maxHeight
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Column(
                    Modifier.fillMaxWidth().heightIn(min = room).padding(horizontal = Shapes.gutter),
                    verticalArrangement = Arrangement.Bottom,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (showLock) {
                        Box(Modifier.size(72.dp).clip(CircleShape).background(colors.mutedBg), contentAlignment = Alignment.Center) { Icon(Icons.Lock, colors.ink) }
                        Gap(16.dp)
                    } else if (step != null) {
                        StepDots(step)
                        Gap(16.dp)
                    }
                    Heading(heading, T.screen.copy(textAlign = center))
                    if (line != null) {
                        Gap(4.dp)
                        Txt(line, T.body.copy(textAlign = center), colors.ink2)
                    }
                    Gap(20.dp)
                    Dots(entered, dotsError, shaking, shakeX)
                    Gap(12.dp)
                    Box(Modifier.fillMaxWidth().heightIn(min = 22.dp), contentAlignment = Alignment.TopCenter) {
                        if (message != null) {
                            Txt(
                                message, T.uiRegular.copy(textAlign = center), if (messageIsError) colors.danger else colors.ink2,
                                Modifier.semantics { if (messageIsError) liveRegion = LiveRegionMode.Assertive },
                            )
                        }
                    }
                    if (links.isNotEmpty()) {
                        Row(Modifier.height(48.dp), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
                            links.forEach { (text, go) -> LinkButton(text, go) }
                        }
                    }
                    Gap(size.padGap)
                }
            }
        }
        val digitDensity = Density(density.density, config.fontScale.coerceAtMost(1.3f))
        CompositionLocalProvider(LocalDensity provides digitDensity) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.width(size.cellWidth * 3).testTag(PinTags.PAD)) {
                    val style = TextStyle(fontFamily = T.body.fontFamily, fontSize = 28.sp, fontWeight = FontWeight.Normal)
                    val digitColor = if (keysOn) colors.ink else colors.ink3
                    @Composable
                    fun DigitKey(d: Int, bottomRow: Boolean) = KeyCell(
                        size, bottomRow, "$d", PinTags.key(d), keysOn, { press(d) },
                        Modifier.onTouchDown({ press(d) }), fill = true,
                    ) { Txt("$d", style, digitColor) }
                    listOf(listOf(1, 2, 3), listOf(4, 5, 6), listOf(7, 8, 9)).forEach { row ->
                        Row { row.forEach { d -> DigitKey(d, bottomRow = false) } }
                    }
                    Row {
                        if (onFingerprint != null) {
                            KeyCell(
                                size, true, fingerprintLabel, PinTags.FINGERPRINT, true, onFingerprint,
                                Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onFingerprint),
                                fill = false,
                            ) { Icon(Icons.Fingerprint, colors.accentText, 28.dp, Modifier.offset(y = (-1).dp)) }
                        } else {
                            Spacer(Modifier.width(size.cellWidth))
                        }
                        DigitKey(0, bottomRow = true)
                        KeyCell(
                            size, true, "Delete", PinTags.BACKSPACE, canDelete, ::delete,
                            Modifier.onTouchDown(::delete, ::clearAll), fill = false, clearAll = ::clearAll,
                        ) { Icon(Icons.Backspace, if (canDelete) colors.ink else colors.ink3, 28.dp) }
                    }
                }
                Gap(32.dp)
            }
        }
    }
}

@Composable
private fun rememberPadSize(): PadSize {
    val config = LocalConfiguration.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val top = WindowInsets.statusBars.getTop(density)
    val bottom = WindowInsets.navigationBars.getBottom(density)
    val windowPx = remember(config) {
        runCatching { context.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds.height() }
            .getOrNull()?.takeIf { it > 0 } ?: with(density) { config.screenHeightDp.dp.roundToPx() }
    }
    val available = (windowPx - top - bottom) / density.density
    return PadSize.of(available, config.fontScale)
}


private class PinBuffer {
    val bytes = ByteArray(6)
    var count by mutableIntStateOf(0)

    fun add(d: Int): Boolean {
        if (count >= 6) return false
        bytes[count] = ('0' + d).code.toByte()
        count++
        return count == 6
    }

    fun back() {
        if (count > 0) bytes[--count] = 0
    }

    fun take(): ByteArray = bytes.copyOf().also { clear() }

    fun clear() {
        bytes.fill(0)
        count = 0
    }
}

@Composable
internal fun SetPinSteps(onBack: () -> Unit, onDone: suspend (ByteArray) -> String?, topTitle: String? = null) {
    val buf = remember { PinBuffer() }
    var first by remember { mutableStateOf<ByteArray?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var rejects by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        onDispose {
            buf.clear()
            first?.fill(0)
        }
    }
    val confirming = first != null
    fun digit(d: Int) {
        if (busy) return
        error = null
        if (!buf.add(d)) return
        val pin = buf.take()
        val f = first
        if (f == null) {
            if (PinVault.isWeak(String(pin, Charsets.US_ASCII))) {
                pin.fill(0)
                error = PinText.WEAK
                rejects++
            } else {
                first = pin
                error = null
            }
            return
        }
        val same = f.contentEquals(pin)
        pin.fill(0)
        if (!same) {
            f.fill(0)
            first = null
            error = PinText.MISMATCH
            rejects++
            return
        }
        busy = true
        scope.launch {
            val e = onDone(f)
            f.fill(0)
            first = null
            busy = false
            error = e
        }
    }
    PinPad(
        pane = if (confirming) PinText.CONFIRM else PinText.SET,
        heading = if (confirming) PinText.CONFIRM else PinText.SET,
        entered = if (busy) 6 else buf.count,
        onDigit = ::digit,
        onBackspace = { buf.back(); error = null },
        onClear = { buf.clear(); error = null },
        message = error,
        dotsError = error != null && buf.count == 0,
        rejects = rejects,
        digitsOn = !busy,
        step = if (confirming) 2 else 1,
        topTitle = topTitle,
        onBack = {
            if (confirming) {
                first?.fill(0)
                first = null
                buf.clear()
            } else {
                onBack()
            }
        },
    )
}

@Composable
internal fun PadHost(req: PadRequest, model: AppModel, activity: Activity) {
    val gate = model.gate
    val scope = rememberCoroutineScope()
    val buf = remember(req) { PinBuffer() }
    var message by remember(req) { mutableStateOf<String?>(null) }
    var wrongDots by remember(req) { mutableStateOf(false) }
    var rejects by remember(req) { mutableIntStateOf(0) }
    val view = LocalView.current
    var checking by remember(req) { mutableStateOf(false) }
    var waitMs by remember(req) { mutableLongStateOf(0L) }
    var phraseReset by remember(req) { mutableStateOf<Pair<WalletSecret, List<Long>>?>(null) }
    var askPhrase by remember(req) { mutableStateOf(false) }
    var fpUsable by remember(req) { mutableStateOf(gate.fingerprintFor(req)) }
    val fpLabel = remember { gate.biometricLabel() }

    fun dropForgot() {
        phraseReset?.first?.close()
        phraseReset = null
        askPhrase = false
    }
    DisposableEffect(req) {
        onDispose {
            buf.clear()
            dropForgot()
        }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, req) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) dropForgot() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(req) {
        while (true) {
            val g = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                if (req.kind == PadKind.OLD_PIN) PinLimiter.Gate.Open else gate.vault.limiter.gate()
            }
            waitMs = (g as? PinLimiter.Gate.Wait)?.msLeft ?: 0L
            if (waitMs > 0 && req.kind == PadKind.CHECK) {
                gate.finish(req, null)
                return@LaunchedEffect
            }
            delay(if (waitMs > 0) 1000 else 5000)
        }
    }

    fun fingerprint() = scope.launch {
        val (title, subtitle) = PinText.sheetTitle(req)
        val key = gate.fingerprintKey(activity, req, title, PinText.USE_PIN, subtitle)
        if (key != null) {
            req.byFingerprint = true
            gate.finish(req, key)
        } else if (!gate.fingerprintUsable()) {
            fpUsable = false
        }
    }
    LaunchedEffect(req) { if (fpUsable) fingerprint() }

    fun forgot() {
        askPhrase = true
    }

    fun digit(d: Int) {
        if (checking || waitMs > 0) return
        message = null
        wrongDots = false
        if (!buf.add(d)) return
        val pin = buf.take()
        checking = true
        scope.launch {
            try {
                if (req.kind == PadKind.OLD_PIN) {
                    when (val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { gate.vault.tryOldPin(pin) }) {
                        is PinVault.OldPinTry.Ok -> { PinHaptics.confirm(view); req.oldVault = r.idHex; gate.finish(req, r.key) }
                        is PinVault.OldPinTry.Waiting -> { message = PinText.wait(r.msLeft); wrongDots = false }
                        PinVault.OldPinTry.StorageFailed -> { message = PinText.STORAGE; wrongDots = false }
                        else -> { message = PinText.WRONG; wrongDots = true; rejects++ }
                    }
                    return@launch
                }
                when (val r = gate.tryPin(pin)) {
                    is PinVault.PinTry.Ok -> { PinHaptics.confirm(view); gate.finish(req, r.key) }
                    is PinVault.PinTry.Wrong -> {
                        message = PinText.wrong(r.count)
                        wrongDots = true
                        rejects++
                        if (r.waitMs > 0) waitMs = r.waitMs
                    }
                    is PinVault.PinTry.Waiting -> waitMs = r.msLeft
                    PinVault.PinTry.StorageFailed -> { message = PinText.STORAGE; wrongDots = false }
                    PinVault.PinTry.Unusable -> { message = PinText.UNUSABLE; wrongDots = false }
                }
            } finally {
                pin.fill(0)
                checking = false
            }
        }
    }

    val pr = phraseReset
    if (pr != null) {
        SetPinSteps(onBack = { dropForgot() }, onDone = { pin ->
            when (val end = finishForgot(gate, pin, pr)) {
                is ForgotEnd.Done -> {
                    PinHaptics.confirm(view)
                    pr.first.close()
                    phraseReset = null
                    model.afterNewPin(end.key)
                    req.byReset = true
                    gate.finish(req, end.key)
                    null
                }
                ForgotEnd.Storage -> PinText.STORAGE
                ForgotEnd.Failed -> {
                    dropForgot()
                    message = PinText.NOT_RESET
                    wrongDots = false
                    null
                }
            }
        })
        return
    }
    if (askPhrase) {
        PhraseEntry(
            heading = PinText.PHRASE,
            activity = activity,
            onBack = { askPhrase = false },
            onSubmit = { text ->
                when (val m = model.matchPhrase(text)) {
                    is AppModel.PhraseMatch.Ok -> { phraseReset = m.secret to m.vaults; askPhrase = false; null }
                    is AppModel.PhraseMatch.Error -> m.text
                }
            },
        )
        return
    }

    val waiting = waitMs > 0
    val heading = when {
        waiting -> PinText.wait(waitMs)
        req.kind == PadKind.CHECK -> PinText.CHECK
        req.kind == PadKind.OLD_PIN -> PinText.ENTER_OLD
        else -> PinText.ENTER
    }
    val links = buildList {
        if (req.kind != PadKind.OLD_PIN) add(PinText.FORGOT to { forgot(); Unit })
        if (req.kind == PadKind.CHECK) add(PinText.SKIP to { gate.checkDone(); gate.finish(req, null) })
    }
    val back: () -> Unit = when (req.kind) {
        PadKind.UNLOCK -> { { activity.finish() } }
        PadKind.CHECK -> { { gate.checkDone(); gate.finish(req, null) } }
        else -> { { gate.finish(req, null) } }
    }
    PinPad(
        pane = when (req.kind) {
            PadKind.CHECK -> PinText.CHECK
            PadKind.OLD_PIN -> PinText.ENTER_OLD
            else -> PinText.ENTER
        },
        heading = heading,
        entered = if (checking) 6 else buf.count,
        onDigit = ::digit,
        onBackspace = { buf.back(); message = null; wrongDots = false },
        onClear = { buf.clear(); message = null; wrongDots = false },
        line = req.line,
        message = if (waiting) null else message,
        dotsError = wrongDots && buf.count == 0 && !checking && !waiting,
        rejects = rejects,
        links = links,
        digitsOn = !waiting && !checking,
        onFingerprint = if (fpUsable) ({ fingerprint(); Unit }) else null,
        fingerprintLabel = fpLabel,
        lockCircle = req.kind == PadKind.UNLOCK,
        topTitle = req.bar,
        onBack = if (req.kind == PadKind.SEND || req.kind == PadKind.ACTION || req.kind == PadKind.OLD_PIN) back else null,
        onSystemBack = back,
    )
}

@Composable
internal fun PhraseEntry(
    heading: String,
    activity: Activity,
    onBack: () -> Unit,
    onSubmit: suspend (String) -> String?,
    link: Pair<String, () -> Unit>? = null,
) {
    var field by remember { mutableStateOf(TextFieldValue("")) }
    var focused by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pasted by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val n = field.text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
    val counter = if (n <= 12) "$n of 12 words" else if (n <= 24) "$n of 24 words" else "$n words"
    Screen(
        pane = heading,
        onBack = onBack,
        bottom = {
            PrimaryButton("Continue", {
                busy = true
                scope.launch {
                    error = onSubmit(field.text)
                    busy = false
                    if (error == null) {
                        val cm = activity.getSystemService(ClipboardManager::class.java)
                        val now = runCatching { cm.primaryClip?.getItemAt(0)?.coerceToText(activity)?.toString() }.getOrNull()
                        if (pasted != null && now == pasted) cm.clearPrimaryClip()
                    }
                }
            }, Modifier.fillMaxWidth(), enabled = n >= 12 && !busy)
        },
    ) {
        Section {
            Heading(heading)
            Gap(20.dp)
            Box(Modifier.fillMaxWidth().heightIn(min = 140.dp).fieldBox(focused, error != null, colors).padding(16.dp)) {
                FlickTextField(
                    field,
                    { field = it; error = null },
                    Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics {
                        contentDescription = "Recovery phrase"
                        error?.let { error(it) }
                    },
                    textStyle = T.body.copy(color = colors.ink),
                    visualTransformation = phraseMaskTransformation(),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password, imeAction = ImeAction.Done,
                    ),
                )
            }
            Gap(12.dp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(counter, T.uiRegular, colors.ink2, Modifier.weight(1f))
                SecondaryButton("Paste", {
                    val cm = activity.getSystemService(ClipboardManager::class.java)
                    val text = cm.primaryClip?.getItemAt(0)?.coerceToText(activity)?.toString() ?: ""
                    field = TextFieldValue(text, TextRange(text.length))
                    pasted = text
                }, icon = Icons.Paste)
            }
            if (link != null) {
                Gap(8.dp)
                LinkButton(link.first, link.second, modifier = Modifier.offset(x = (-4).dp))
            }
            error?.let {
                Gap(12.dp)
                Row(Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Alert, colors.danger, 20.dp)
                    Spacer(Modifier.width(8.dp))
                    Txt(it, T.uiRegular, colors.danger)
                }
            }
        }
    }
}

@Composable
internal fun SetPinRoute(nav: Nav, model: AppModel, purpose: Route.SetPinPurpose) {
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current
    if (purpose == Route.SetPinPurpose.CHANGE) {
        DisposableEffect(owner) {
            val obs = LifecycleEventObserver { _, e ->
                if (e == Lifecycle.Event.ON_STOP) {
                    model.dropSetPinKey()
                    nav.back()
                }
            }
            owner.lifecycle.addObserver(obs)
            onDispose { owner.lifecycle.removeObserver(obs) }
        }
    }
    when (purpose) {
        Route.SetPinPurpose.CREATE, Route.SetPinPurpose.IMPORT -> SetPinSteps(
            onBack = { model.dropPendingPin(); nav.back() },
            onDone = { pin ->
                model.holdPin(pin)
                PinHaptics.confirm(view)
                nav.replaceTop(if (purpose == Route.SetPinPurpose.CREATE) Route.Backup else Route.Import())
                null
            },
        )
        Route.SetPinPurpose.CHANGE -> SetPinSteps(
            onBack = { model.dropSetPinKey(); nav.back() },
            onDone = { pin ->
                model.changePin(pin).also {
                    if (it == null) PinHaptics.confirm(view)
                    if (it == null || it == "cancelled") nav.back()
                }?.takeIf { it != "cancelled" }
            },
        )
        Route.SetPinPurpose.MIGRATE -> Unit
    }
}

internal sealed interface ForgotEnd {
    class Done(val key: VaultKey) : ForgotEnd

    data object Storage : ForgotEnd

    data object Failed : ForgotEnd
}

internal suspend fun finishForgot(gate: KeyGate, pin: ByteArray, phrase: Pair<WalletSecret, List<Long>>): ForgotEnd =
    try {
        val (secret, vaults) = phrase
        ForgotEnd.Done(gate.resetWithPhrase(pin, secret, vaults))
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: java.io.IOException) {
        ForgotEnd.Storage
    } catch (_: Exception) {
        ForgotEnd.Failed
    }

@Composable
internal fun UpdateScreen(model: AppModel, activity: Activity) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    var setting by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }
    fun prompts() = scope.launch {
        started = true
        val pending = model.migrationPending()
        pending.forEachIndexed { i, id -> if (!model.openV1(activity, id, i + 1, pending.size)) return@launch }
        setting = true
    }
    LaunchedEffect(Unit) { if (!DebugEndpoints.noAuthVault) prompts() }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP && model.authPromptsOpen() == 0) {
                model.dropMigration()
                setting = false
                started = false
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    if (setting) {
        SetPinSteps(
            onBack = { model.dropMigration(); activity.finish() },
            onDone = { pin -> model.finishMigration(activity, pin).also { if (it == null) PinHaptics.confirm(view) } },
        )
        return
    }
    Screen(
        pane = "Locked",
        scroll = false,
        gradient = true,
        onSystemBack = { activity.finish() },
        bottom = { PrimaryButton(if (started) "Continue" else "Unlock", { prompts() }, Modifier.fillMaxWidth()) },
    ) {
        Spacer(Modifier.weight(1f))
        Section {
            Box(Modifier.size(72.dp).clip(CircleShape).background(colors.mutedBg), contentAlignment = Alignment.Center) { Icon(Icons.Lock, colors.ink) }
            Gap(16.dp)
            Heading("Flick Wallet")
            Gap(32.dp)
        }
    }
}

@Composable
internal fun RekeyScreen(nav: Nav, model: AppModel, activity: Activity) {
    val scope = rememberCoroutineScope()
    val wallet by model.wallet.collectAsStateWithLifecycle()
    val stranded by model.stranded.collectAsStateWithLifecycle()
    PhraseEntry(
        heading = "Enter ${wallet?.name ?: "your"}'s phrase".replace("your's", "your"),
        activity = activity,
        onBack = { nav.back() },
        onSubmit = { text -> model.rekey(activity, text).also { if (it == null) nav.back() } },
        link = if (stranded) PinText.USE_OLD to { scope.launch { if (model.useOldPin() == null) nav.back() }; Unit } else null,
    )
}
