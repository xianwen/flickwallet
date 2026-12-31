package app.flickwallet.screens

import android.app.Activity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import app.flickwallet.R
import app.flickwallet.core.WalletNaming
import app.flickwallet.data.store.WalletRules
import app.flickwallet.model.AppModel
import app.flickwallet.model.AppText
import app.flickwallet.model.DebugEndpoints
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Heading
import app.flickwallet.ui.Icon
import app.flickwallet.ui.IconButton
import app.flickwallet.ui.Icons
import app.flickwallet.ui.FlickTextField
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.Screen
import app.flickwallet.ui.Section
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.ui.fieldBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object NamingTags {
    const val FIELD = "naming-field"
    const val CLEAR = "naming-clear"
    const val COUNTER = "naming-counter"
    const val MESSAGE = "naming-message"
    const val SUBMIT = "naming-submit"
}

internal data class NamingState(
    val check: WalletNaming.Check,
    val fallback: String,
) {
    val ok: Boolean get() = check is WalletNaming.Check.Ok || check == WalletNaming.Check.Blank
}

@Composable
internal fun rememberNamingState(model: AppModel, text: String): NamingState? {
    val names by produceState<Pair<List<String>, String>?>(null) {
        value = withContext(Dispatchers.Default) { model.takenWalletNames() to model.nextWalletName() }
    }
    val state by produceState<NamingState?>(null, text, names) {
        val (taken, fallback) = names ?: return@produceState
        value = withContext(Dispatchers.Default) {
            NamingState(WalletNaming.check(text, taken), fallback)
        }
    }
    return state
}

@Composable
internal fun ColumnScope.WalletNameStep(text: String, onText: (String) -> Unit, state: NamingState?) {
    var focused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val count = WalletRules.MAX_NAME
    val typed = state?.check?.let { if (it is WalletNaming.Check.TooLong) it.count else null } ?: text.trim().length
    val error = when (val c = state?.check) {
        is WalletNaming.Check.Taken -> AppText(R.string.naming_taken)
        is WalletNaming.Check.TooLong -> AppText(R.string.naming_too_long, count)
        else -> null
    }
    Section {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Txt(AppText(R.string.naming_label), T.uiRegular, colors.ink, Modifier.weight(1f).clearAndSetSemantics { })
            Txt(
                AppText(R.string.naming_count, typed, count), T.uiRegular.copy(textDirection = TextDirection.Ltr), if (typed > count) colors.danger else colors.ink2,
                Modifier.testTag(NamingTags.COUNTER).semantics { contentDescription = AppText(R.string.rename_count, typed, count) },
                maxLines = 1,
            )
        }
        Gap(8.dp)
        Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).fieldBox(focused, error != null, colors).padding(start = 16.dp), contentAlignment = Alignment.CenterStart) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
                    if (text.isEmpty() && state != null) Txt(state.fallback, T.body, colors.ink3, Modifier.clearAndSetSemantics { }, maxLines = 1)
                    FlickTextField(
                        text,
                        onText,
                        Modifier.fillMaxWidth().testTag(NamingTags.FIELD).focusRequester(focus)
                            .onFocusChanged { focused = it.isFocused }
                            .semantics {
                                contentDescription = AppText(R.string.naming_label_spoken)
                                if (error != null) error(error)
                            },
                        textStyle = T.body.copy(color = colors.ink),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (state?.ok == false) focus.requestFocus() else focusManager.clearFocus() }),
                    )
                }
                if (text.isNotEmpty()) {
                    Box(Modifier.testTag(NamingTags.CLEAR)) { IconButton(Icons.Close, AppText(R.string.naming_clear), { onText("") }, colors.ink2) }
                } else {
                    Spacer(Modifier.width(16.dp))
                }
            }
        }
        if (error != null) {
            Gap(8.dp)
            Row(Modifier.testTag(NamingTags.MESSAGE).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.Top) {
                Icon(Icons.Alert, colors.danger, 20.dp)
                Spacer(Modifier.width(8.dp))
                Txt(error, T.uiRegular, colors.danger)
            }
        }
    }
}

@Composable
fun NameWalletScreen(nav: Nav, model: AppModel, activity: Activity?, first: Boolean) {
    val text by model.walletNameDraft.collectAsStateWithLifecycle()
    val state = rememberNamingState(model, text)
    val scope = rememberCoroutineScope()
    var creating by remember { mutableStateOf(false) }
    val title = AppText(R.string.welcome_create)
    fun back() {
        model.walletNameDraft.value = ""
        nav.back()
    }
    Screen(
        pane = title,
        onBack = { back() },
        bottom = {
            PrimaryButton(
                AppText(R.string.naming_create),
                {
                    if (state?.ok != true || creating) return@PrimaryButton
                    if (first && !DebugEndpoints.noAuthVault) {
                        nav.push(Route.SetPin(Route.SetPinPurpose.CREATE))
                    } else if (activity != null) {
                        creating = true
                        scope.launch {
                            try {
                                if (model.createNow(activity, text) == AppModel.SaveResult.Ok) {
                                    model.walletNameDraft.value = ""
                                    nav.reset(Route.Home)
                                }
                            } finally {
                                creating = false
                            }
                        }
                    }
                },
                Modifier.fillMaxWidth().testTag(NamingTags.SUBMIT),
                enabled = state?.ok == true && !creating,
            )
        },
    ) {
        Section {
            Heading(title)
            Gap(24.dp)
        }
        WalletNameStep(text, { model.walletNameDraft.value = it }, state)
    }
}
