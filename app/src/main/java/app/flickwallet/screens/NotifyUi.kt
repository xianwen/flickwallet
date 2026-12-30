package app.flickwallet.screens

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.R
import app.flickwallet.model.AppModel
import app.flickwallet.model.AppText
import app.flickwallet.notify.NotifyPrefs
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.RowTile
import app.flickwallet.ui.T
import app.flickwallet.ui.ToggleRow
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

enum class NotifyRow {
    ON,
    OFF,
    ASK,
    ANDROID_OFF,
    ;

    companion object {
        fun of(enabled: Boolean, systemAllowed: Boolean, sdk: Int, systemAsked: Boolean): NotifyRow = when {
            !enabled -> OFF
            systemAllowed -> ON
            sdk >= 33 && !systemAsked -> ASK
            else -> ANDROID_OFF
        }
    }
}

@Composable
private fun resumes(): Int {
    var n by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) n++ }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    return n
}

@Composable
private fun askAndroid(onDone: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onDone() }
    return {
        NotifyPrefs.prefs(context).edit { putBoolean(NotifyPrefs.SYSTEM_ASKED, true) }
        NotifyPrefs.markPrompted(context)
        if (Build.VERSION.SDK_INT >= 33) launcher.launch(Manifest.permission.POST_NOTIFICATIONS) else onDone()
    }
}

@Composable
fun NotificationsRow(model: AppModel) {
    val context = LocalContext.current
    var bump by remember { mutableIntStateOf(0) }
    val tick = resumes() + bump
    val state = remember(tick) { rowOf(context) }
    val ask = askAndroid { bump++ }
    NotificationsRowFor(
        state,
        turnOff = {
            setEnabled(context, false)
            runCatching { model.notifier.clearAll() }
            bump++
        },
        turnOn = {
            setEnabled(context, true)
            when (rowOf(context)) {
                NotifyRow.ASK -> ask()
                NotifyRow.ANDROID_OFF -> context.startActivity(NotifyPrefs.androidSettings(context))
                else -> Unit
            }
            bump++
        },
        ask = { ask() },
        openAndroid = { context.startActivity(NotifyPrefs.androidSettings(context)) },
    )
}

@Composable
internal fun NotificationsRowFor(state: NotifyRow, turnOff: () -> Unit, turnOn: () -> Unit, ask: () -> Unit, openAndroid: () -> Unit) {
    val bell: @Composable () -> Unit = { RowTile(Icons.Bell) }
    val on = state == NotifyRow.ON
    ToggleRow(
        NOTIFICATIONS_TITLE, on, leading = bell,
        sub = if (state == NotifyRow.ANDROID_OFF) NOTIFICATIONS_ANDROID_OFF else null,
        onChange = {
            when (state) {
                NotifyRow.ON -> turnOff()
                NotifyRow.OFF -> turnOn()
                NotifyRow.ASK -> ask()
                NotifyRow.ANDROID_OFF -> openAndroid()
            }
        },
    )
}

internal val NOTIFICATIONS_TITLE: String get() = AppText(R.string.notify_settings_title)

internal val NOTIFICATIONS_ANDROID_OFF: String get() = AppText(R.string.notify_android_off)

private fun rowOf(c: Context) = NotifyRow.of(
    NotifyPrefs.enabled(c), NotifyPrefs.systemAllowed(c), Build.VERSION.SDK_INT,
    NotifyPrefs.prefs(c).getBoolean(NotifyPrefs.SYSTEM_ASKED, false),
)

private fun setEnabled(c: Context, on: Boolean) = NotifyPrefs.prefs(c).edit { putBoolean(NotifyPrefs.ENABLED, on) }

class NotifyPrompt(val due: Boolean, val recheck: () -> Unit)

@Composable
fun rememberNotifyPrompt(model: AppModel): NotifyPrompt {
    val context = LocalContext.current
    val changes by model.notifier.promptChanges.collectAsStateWithLifecycle()
    var bump by remember { mutableIntStateOf(0) }
    val tick = resumes() + bump
    val due = remember(tick, changes) { NotifyPrefs.promptDue(context) }
    return NotifyPrompt(due) { bump++ }
}

@Composable
fun NotifyPromptBar(model: AppModel, prompt: NotifyPrompt = rememberNotifyPrompt(model)) {
    val context = LocalContext.current
    val ask = askAndroid { prompt.recheck() }
    if (!prompt.due) return
    NotifyPromptRow(onTurnOn = { ask(); prompt.recheck() }, onClose = { NotifyPrefs.markPrompted(context); prompt.recheck() })
}

@Composable
internal fun NotifyPromptRow(onTurnOn: () -> Unit, onClose: () -> Unit) =
    HomePromptRow(stringResource(R.string.notify_prompt), stringResource(R.string.notify_turn_on), stringResource(R.string.notify_turn_on_spoken), onTurnOn, onClose)

@Composable
internal fun HomePromptRow(text: String, action: String, actionSpoken: String, onAction: () -> Unit, onClose: () -> Unit) {
    val c = colors
    val close = stringResource(R.string.action_close)
    Row(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp)).background(c.raised).border(1.dp, c.line, RoundedCornerShape(16.dp))
            .padding(start = 16.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(text, T.uiRegular, c.ink, Modifier.weight(1f).padding(vertical = 12.dp))
        Box(
            Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onAction)
                .semantics { contentDescription = actionSpoken }.padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) { Txt(action, T.ui, c.accentText) }
        Box(
            Modifier.size(48.dp).clickable(role = Role.Button, onClick = onClose)
                .semantics { contentDescription = close; role = Role.Button },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Close, c.ink2, 20.dp) }
    }
}
