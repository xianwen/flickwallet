package app.flickwallet.screens

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.flickwallet.R
import app.flickwallet.model.AppText
import app.flickwallet.model.InlineRename
import app.flickwallet.ui.FlickTextField
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.ui.fieldBox

internal const val RENAME_TAKEN_DELAY_MS = 400L

internal const val RENAME_MOTION_MS = 200

private val KEYBOARD_CLEARANCE = 16.dp

@Stable
internal class RenameState {
    var target by mutableStateOf<InlineRename.Target?>(null)
        private set
    var value by mutableStateOf(TextFieldValue(""))
    var overLimit by mutableStateOf(false)
    var takenShown by mutableStateOf(false)

    internal var row: LayoutCoordinates? = null
    internal var hideKeyboard: () -> Unit = {}

    fun open(t: InlineRename.Target, name: String) {
        if (target != null) return
        value = TextFieldValue(name, TextRange(0, name.length))
        overLimit = false
        takenShown = false
        target = t
    }

    fun close() {
        if (target == null) return
        target = null
        row = null
        overLimit = false
        takenShown = false
        hideKeyboard()
    }
}

@Composable
internal fun rememberRenameState(): RenameState {
    val state = remember { RenameState() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    SideEffect { state.hideKeyboard = { keyboard?.hide(); focus.clearFocus(force = true) } }
    return state
}

internal fun Modifier.renameRow(state: RenameState): Modifier = onGloballyPositioned { state.row = it }

internal fun Modifier.renameOutsideTaps(state: RenameState, onTopBar: () -> Unit, onOutside: () -> Unit): Modifier = composed {
    val density = LocalDensity.current
    val topBar = WindowInsets.statusBars.getTop(density) + with(density) { 56.dp.roundToPx() }
    val top by rememberUpdatedState(onTopBar)
    val out by rememberUpdatedState(onOutside)
    val self = remember { arrayOfNulls<LayoutCoordinates>(1) }
    onGloballyPositioned { self[0] = it }.pointerInput(state) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (state.target == null) return@awaitEachGesture
            val me = self[0]
            val row = state.row
            val inside = me != null && row != null && row.isAttached && me.localBoundingBoxOf(row).contains(down.position)
            if (inside) return@awaitEachGesture
            down.consume()
            if (down.position.y < topBar) top() else out()
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                e.changes.forEach { it.consume() }
                if (e.changes.none { it.pressed }) break
            }
        }
    }
}

@Composable
internal fun RenameLifecycle(state: RenameState) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) state.close() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val seen = remember { booleanArrayOf(false) }
    LaunchedEffect(imeOpen, state.target) {
        when {
            state.target == null -> seen[0] = false
            imeOpen -> seen[0] = true
            seen[0] -> {
                seen[0] = false
                state.close()
            }
        }
    }
}

@Composable
internal fun RenameField(
    state: RenameState,
    label: String,
    below: Dp,
    taken: Boolean,
    saveOn: Boolean,
    address: String,
    onSave: () -> Unit,
    onDone: () -> Unit,
    onValue: (TextFieldValue) -> Unit,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val requester = remember { BringIntoViewRequester() }
    val density = LocalDensity.current
    var height by remember { mutableIntStateOf(0) }
    var width by remember { mutableIntStateOf(0) }
    val ime = WindowInsets.ime.getBottom(density)
    LaunchedEffect(Unit) {
        runCatching { focus.requestFocus() }
        keyboard?.show()
    }
    LaunchedEffect(ime, height) {
        if (height == 0) return@LaunchedEffect
        val extra = with(density) { (below + KEYBOARD_CLEARANCE).toPx() }
        requester.bringIntoView(Rect(0f, 0f, width.toFloat(), height + extra))
    }
    val lineH = with(density) { if (T.uiRegular.lineHeight.isSpecified) T.uiRegular.lineHeight.toDp() else 21.6.dp }
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(requester).onSizeChanged { height = it.height; width = it.width }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f).height(56.dp).fieldBox(focused = true, error = taken, c = colors).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                FlickTextField(
                    state.value,
                    onValue,
                    Modifier.fillMaxWidth().focusRequester(focus).testTag(AccountTags.RENAME_FIELD).semantics {
                        contentDescription = label
                        if (taken) error("Name in use")
                    },
                    textStyle = T.body.copy(color = colors.ink),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onDone() }),
                )
            }
            PrimaryButton(AppText(R.string.rename_save), onSave, Modifier.width(76.dp).height(56.dp).testTag(AccountTags.RENAME_SAVE), enabled = saveOn)
        }
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier.fillMaxWidth().heightIn(min = lineH).testTag(AccountTags.RENAME_LINE).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            contentAlignment = Alignment.CenterStart,
        ) {
            when (InlineRename.line(taken, state.overLimit)) {
                InlineRename.Line.TAKEN -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Alert, colors.danger, 20.dp)
                    Spacer(Modifier.width(8.dp))
                    Txt(AppText(R.string.rename_in_use), T.uiRegular, colors.danger, maxLines = 1)
                }
                InlineRename.Line.MAX -> Txt(AppText(R.string.rename_max, app.flickwallet.data.store.WalletRules.MAX_NAME), T.uiRegular, colors.ink2, Modifier.clearAndSetSemantics { contentDescription = AppText(R.string.rename_max_spoken, app.flickwallet.data.store.WalletRules.MAX_NAME) }, maxLines = 1)
                InlineRename.Line.ADDRESS -> if (address.isNotEmpty()) Txt(address.replace("…", "…​"), T.uiRegular, colors.ink2, maxLines = 1)
            }
        }
    }
}
