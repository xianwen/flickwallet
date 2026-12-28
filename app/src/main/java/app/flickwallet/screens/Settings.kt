package app.flickwallet.screens

import app.flickwallet.ui.SecondaryButton
import app.flickwallet.ui.PrimaryButton
import android.app.Activity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.flickwallet.BuildConfig
import app.flickwallet.auth.Auth
import app.flickwallet.model.AppModel
import app.flickwallet.model.LockTimeout
import app.flickwallet.model.PhraseGate
import app.flickwallet.model.PhraseReveal
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Heading
import app.flickwallet.ui.Icons
import app.flickwallet.ui.Note
import app.flickwallet.ui.NavRow
import app.flickwallet.ui.RadioGroup
import app.flickwallet.ui.RowTile
import app.flickwallet.ui.TileTone
import app.flickwallet.ui.Screen
import app.flickwallet.ui.Section
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.AssetSort
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletGroup
import app.flickwallet.model.EndpointHealth
import app.flickwallet.model.PadKind
import app.flickwallet.model.PadRequest
import app.flickwallet.model.WalletSheet
import app.flickwallet.ui.Card
import app.flickwallet.ui.LabelValue
import app.flickwallet.ui.NavBarSpace
import app.flickwallet.ui.Sheet
import app.flickwallet.ui.ToggleRow
object SettingsTags {
    const val VERSION = "settings-version"
    const val FINALITY = "settings-finality-sheet"
    const val LOCK_SHEET = "settings-lock-sheet"
    const val ASSETS_CARD = "settings-assets-card"
    const val WALLETS_CARD = "settings-wallets-card"
    const val GENERAL_CARD = "settings-general-card"
    const val ADVANCED_CARD = "settings-advanced-card"
    const val ABOUT_CARD = "settings-about-card"
}

@Composable
fun SettingsScreen(nav: Nav, model: AppModel, activity: Activity) {
    androidx.compose.runtime.LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos { }
        android.os.Trace.endAsyncSection("tap:settings", 0)
    }
    var lock by remember { mutableStateOf(model.lockTimeout) }
    var lockSheet by remember { mutableStateOf(false) }
    var finalitySheet by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val wallet by model.wallet.collectAsStateWithLifecycle()
    val list by model.walletList.collectAsStateWithLifecycle()
    val rows by model.activity.collectAsStateWithLifecycle()
    val refreshEnd by model.refreshEnds.collectAsStateWithLifecycle()
    val finality by androidx.compose.runtime.produceState<String?>(null, wallet, rows, refreshEnd) {
        val w = wallet
        value = if (w == null) null else withContext(Dispatchers.IO) { model.finalityEvidence(w.id, w.address) }
    }
    val groupList by model.walletGroups.collectAsStateWithLifecycle(emptyList())
    val sort by model.assetSort.collectAsStateWithLifecycle()
    val home = model.home.collectAsStateWithLifecycle()
    val assetsValue by remember {
        androidx.compose.runtime.derivedStateOf {
            val under = home.value?.takeIf { wallet == null || it.walletId == wallet?.id }?.view?.takeIf { !it.loading }?.rows?.associate { it.asset to it.underOne }
            AssetsSubtitle.of(sort, under)
        }
    }
    val health by model.endpointStatus.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { model.updates.resetManual() }
    val update by model.updates.state.collectAsStateWithLifecycle()
    var updateCopied by remember { mutableStateOf(false) }
    Screen(pane = "Settings", title = "Settings", onBack = { nav.back() }) {
        SettingsContent(
            assetsValue = assetsValue,
            wallets = SettingsWallets.rows(list, groupList, wallet?.id),
            lock = lock.short,
            health = health,
            notifications = { NotificationsRow(model) },
            onAssets = { nav.push(Route.Assets) },
            onWallet = { id -> nav.push(Route.Wallet(id)) },
            onAddWallet = { nav.push(Route.AddWallet) },
            onLock = { lockSheet = true },
            onEndpoints = { nav.push(Route.Endpoints) },
            onVersionLongPress = { if (finality != null) finalitySheet = true },
            pinRows = { PinRows(nav, model, activity, lock == LockTimeout.OFF) },
            updateRows = {
                UpdateRows(
                    update, updateCopied,
                    onCheck = { model.updates.checkNow() },
                    onOpen = { if (!openSite(activity)) updateCopied = true },
                )
            },
        )
        NavBarSpace()
    }
    if (lockSheet) {
        Sheet("App lock", onClose = { lockSheet = false }) {
            Box(Modifier.testTag(SettingsTags.LOCK_SHEET)) {
                RadioGroup("App lock", LockTimeout.entries, lock, { t ->
                    if (t.ms <= lock.ms) {
                        lock = t
                        model.setLockTimeout(t)
                        lockSheet = false
                    } else {
                        lockSheet = false
                        scope.launch {
                            if (model.promptPresence(activity, "Change app lock") is Auth.Result.Ok) {
                                lock = t
                                model.setLockTimeout(t)
                            }
                        }
                    }
                }, { it.label })
            }
            Gap(16.dp)
        }
    }
    if (finalitySheet) {
        val text = finality
        if (text == null) {
            LaunchedEffect(Unit) { finalitySheet = false }
        } else {
            Sheet("Finality check", onClose = { finalitySheet = false }) {
                Column(Modifier.testTag(SettingsTags.FINALITY)) {
                    FinalityRows.of(text).forEach { (label, value) -> LabelValue(label, value) }
                }
                Gap(16.dp)
            }
        }
    }
}

@Composable
internal fun SettingsContent(
    assetsValue: String?,
    wallets: List<Pair<Long, String>>,
    lock: String,
    health: EndpointHealth,
    notifications: @Composable () -> Unit,
    onAssets: () -> Unit,
    onWallet: (Long) -> Unit,
    onAddWallet: () -> Unit,
    onLock: () -> Unit,
    onEndpoints: () -> Unit,
    onVersionLongPress: () -> Unit,
    pinRows: @Composable () -> Unit = {},
    updateRows: (@Composable () -> Unit)? = null,
) {
    Gap(16.dp)
    Card(tag = SettingsTags.ASSETS_CARD) {
        NavRow("Assets", assetsValue, onClick = onAssets, leading = { RowTile(Icons.Assets) })
    }
    if (wallets.isNotEmpty()) {
        GroupTitle("Wallets")
        Card(tag = SettingsTags.WALLETS_CARD) {
            wallets.forEach { (id, name) ->
                val l = SettingsWallets.letter(name)
                NavRow(name, onClick = { onWallet(id) }, leading = { if (l != null) RowTile(l) else RowTile(Icons.Wallet) })
            }
            NavRow("Add wallet", onClick = onAddWallet, leading = { RowTile(Icons.Plus) })
        }
    }
    GroupTitle("General")
    Card(tag = SettingsTags.GENERAL_CARD) {
        notifications()
        NavRow("App lock", lock, onClick = onLock, leading = { RowTile(Icons.Lock) })
        pinRows()
    }
    GroupTitle("Advanced")
    Card(tag = SettingsTags.ADVANCED_CARD) {
        val tone = SettingsWallets.endpointsTone(health)
        NavRow(
            "Servers", health.text, onClick = onEndpoints,
            valueColor = when (tone) {
                TileTone.Accent -> colors.ink2
                TileTone.Danger -> colors.danger
                TileTone.Warn -> colors.warn
            },
            leading = { RowTile(Icons.Endpoints, tone) },
        )
    }
    GroupTitle("About")
    Card(tag = SettingsTags.ABOUT_CARD) {
        updateRows?.invoke()
        VersionRow(onLongPress = onVersionLongPress)
    }
}

@Composable
internal fun VersionRow(onLongPress: () -> Unit) {
    var dialog by remember { mutableStateOf(false) }
    NavRow(
        "Version", BuildConfig.VERSION_NAME, onClick = null, chevron = false,
        leading = { RowTile(Icons.Info) },
        modifier = Modifier.testTag(SettingsTags.VERSION)
            .combinedClickable(
                role = Role.Button,
                onClickLabel = "Version info",
                onLongClickLabel = "Finality check",
                onLongClick = onLongPress,
                onClick = { dialog = true },
            ),
    )
    if (dialog) VersionDialog(onDismiss = { dialog = false })
}

object SettingsWallets {
    fun rows(list: List<WalletEntry>, groups: List<WalletGroup>, active: Long?): List<Pair<Long, String>> {
        val byId = groups.associateBy { it.id }
        return WalletSheet.order(list, keep = active)
            .mapNotNull { it.groupId }.distinct()
            .mapNotNull { g -> byId[g]?.let { g to it.name } }
    }

    fun letter(name: String): String? {
        val s = java.text.Normalizer.normalize(name.trim(), java.text.Normalizer.Form.NFC)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (Character.isLetterOrDigit(cp)) return String(Character.toChars(Character.toTitleCase(cp)))
            i += Character.charCount(cp)
        }
        return null
    }

    fun endpointsTone(h: EndpointHealth): TileTone = when {
        h.issues == 0 -> TileTone.Accent
        h.allDown -> TileTone.Danger
        else -> TileTone.Warn
    }
}

object FinalityRows {
    fun of(evidence: String): List<Pair<String, String>> = evidence.lines().mapNotNull { line ->
        val i = line.indexOf(": ")
        if (i <= 0) return@mapNotNull null
        val label = line.substring(0, i).trim().let { if (it == "Wallet") "Account" else it }
        val raw = line.substring(i + 2).trim()
        val value = if (raw.substringBefore(' ').all { it.isLetter() || it == '-' }) raw.replaceFirstChar { it.uppercaseChar() } else raw
        label to value
    }
}

@Composable
fun WalletScreen(nav: Nav, model: AppModel, activity: Activity, groupId: Long) {
    val groupList by model.walletGroups.collectAsStateWithLifecycle(emptyList())
    val list by model.walletList.collectAsStateWithLifecycle()
    val sheetRows by model.sheetRows.collectAsStateWithLifecycle()
    val group = groupList.firstOrNull { it.id == groupId }
    val name = group?.name ?: list.firstOrNull { it.groupId == groupId }?.name ?: ""
    var confirm by remember { mutableStateOf(false) }
    var needsTyping by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Screen(pane = name.ifEmpty { "Wallet" }, title = name, onBack = { nav.back() }) {
        Gap(8.dp)
        Card {
            NavRow("Rename", onClick = { nav.push(Route.Rename(groupId)) })
            NavRow("Recovery phrase", onClick = { model.knownGoneAccount(groupId)?.let { openKeyChanged(nav, model, it) } ?: nav.push(Route.PhraseView(groupId)) })
            var stranded by remember { mutableStateOf(false) }
            LaunchedEffect(list) { stranded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { model.walletAccounts(groupId).any { model.gate.stranded(it.id) } } }
            if (!stranded) NavRow("Remove wallet", onClick = {
                scope.launch {
                    if (model.promptPresence(activity, "Remove $name") is Auth.Result.Ok) {
                        needsTyping = model.walletHasFunds(groupId) || model.walletHasSendInProgress(groupId)
                        confirm = true
                    }
                }
            }, titleColor = colors.danger, chevron = false)
        }
    }
    if (confirm) {
        val members = model.walletAccounts(groupId)
        val only = list.filter { it.address != null }.all { it.groupId == groupId }
        val body = if (only) "Only wallet. Needs its recovery phrase to restore." else "Needs its recovery phrase to restore."
        val sheet = sheetRows.associateBy { it.id }
        val removed = members.map { it.name to (sheet[it.id]?.total ?: "—") }
        RemoveWalletDialog(
            name, body, needsTyping, accounts = removed,
            onConfirm = {
                confirm = false
                scope.launch {
                    when (model.removeWalletGroup(groupId)) {
                        AppModel.RemoveResult.Wiped -> nav.reset(Route.Welcome)
                        is AppModel.RemoveResult.Removed -> nav.reset(Route.Home)
                        AppModel.RemoveResult.Blocked -> Unit
                    }
                }
            },
            onCancel = { confirm = false },
        )
    }
}

@Composable
fun PhraseViewScreen(nav: Nav, model: AppModel, activity: Activity, groupId: Long? = null) {
    val groups by model.walletGroups.collectAsStateWithLifecycle(emptyList())
    val w by model.wallet.collectAsStateWithLifecycle()
    val walletName = groupId?.let { g -> groups.firstOrNull { it.id == g }?.name }
    val lead = when {
        walletName != null -> "These words restore $walletName. Anyone who has them can take your funds."
        w == null -> "Anyone who has these words can take your funds."
        w!!.index > 0 -> "Account ${w!!.index + 1} of this phrase. Anyone with it can take your funds."
        else -> "These words restore ${w!!.name}. Anyone who has them can take your funds."
    }
    PhraseGateScreen(
        lead,
        onLeave = { if (nav.top is Route.PhraseView) nav.back() },
        onKeyChanged = { walletId ->
            if (nav.top is Route.PhraseView) {
                nav.back()
                openKeyChanged(nav, model, walletId)
            }
        },
    ) {
        try {
            model.revealPhrase(activity, groupId, subtitle = walletName)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            PhraseReveal.Failed(PhraseReveal.NOT_SHOWN)
        }
    }
}

internal fun openKeyChanged(nav: Nav, model: AppModel, walletId: Long?) {
    walletId?.let { model.switchTo(it) }
    nav.push(Route.Import(rekey = true))
}

internal object PhraseGateTags {
    const val WARNING = "phrasegate-warning"
    const val SHOW = "phrasegate-show"
    const val CANCEL = "phrasegate-cancel"
    const val DONE = "phrasegate-done"
    const val NOTE = "phrasegate-note"
    const val ERROR = "phrasegate-error"
}

internal object PhraseGateText {
    const val WARNING = "Anyone who sees your recovery phrase can take all the funds in this wallet."
    const val ADVICE = "Never share it. Make sure no one is watching and nothing is recording your screen."
}

@Composable
internal fun PhraseGateScreen(lead: String, onLeave: () -> Unit, onKeyChanged: (Long?) -> Unit = { onLeave() }, reveal: suspend () -> PhraseReveal) {
    val gate = remember { PhraseGate() }
    val scope = rememberCoroutineScope()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) gate.onStop() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            gate.clear()
        }
    }
    val step = gate.step
    if (step is PhraseGate.Step.Shown) {
        Screen(
            pane = "Recovery phrase",
            onBack = onLeave,
            bottom = { PrimaryButton("Done", onLeave, Modifier.fillMaxWidth().testTag(PhraseGateTags.DONE)) },
        ) {
            Section {
                Heading("Recovery phrase")
                Gap(12.dp)
                Txt(lead, T.body, colors.ink2)
                Gap(20.dp)
                WordGrid(step.words)
            }
        }
        return
    }
    val asking = step == PhraseGate.Step.Authenticating
    Screen(
        pane = "Before you see your phrase",
        onBack = onLeave,
        bottom = {
            PrimaryButton("Show phrase", {
                if (gate.confirm()) {
                    scope.launch {
                        val result = reveal()
                        val started = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
                        when (gate.authDone(result, started)) {
                            PhraseGate.Outcome.LEAVE -> onLeave()
                            PhraseGate.Outcome.KEY_CHANGED -> onKeyChanged((result as PhraseReveal.KeyChanged).walletId)
                            else -> {}
                        }
                    }
                }
            }, Modifier.fillMaxWidth().testTag(PhraseGateTags.SHOW), enabled = !asking)
            Gap(12.dp)
            SecondaryButton("Cancel", onLeave, Modifier.fillMaxWidth().testTag(PhraseGateTags.CANCEL), enabled = !asking)
        },
    ) {
        Section {
            Heading("Before you see your phrase", modifier = Modifier.testTag(PhraseGateTags.WARNING))
            Gap(12.dp)
            Note(PhraseGateText.WARNING, colors.warnSoft, colors.warn, Icons.Alert, Modifier.testTag(PhraseGateTags.NOTE))
            Gap(12.dp)
            Txt(PhraseGateText.ADVICE, T.body, colors.ink2)
            gate.error?.let {
                Gap(16.dp)
                Txt(it, T.uiRegular, colors.danger, Modifier.testTag(PhraseGateTags.ERROR))
            }
        }
    }
}

@Composable
fun NotYetScreen(nav: Nav, title: String) {
    Screen(pane = title, title = title, onBack = { nav.back() }) {
        Section {
            Gap(24.dp)
            Txt("This screen comes in the next build.", T.body, colors.ink2, Modifier.padding(top = 8.dp))
        }
    }
}

internal object AssetsSubtitle {
    fun of(pref: AssetSort.Pref?, under: Map<AssetId, Boolean>?): String? {
        pref ?: return null
        val n = if (under == null) pref.hidden.size else AssetSort.visibility(pref, under).values.count { !it.onHome }
        return if (n > 0) "$n hidden" else null
    }
}


@Composable
private fun PinRows(nav: Nav, model: AppModel, activity: Activity, lockOff: Boolean) {
    val gate = model.gate
    val scope = rememberCoroutineScope()
    var fpOn by remember { mutableStateOf(gate.fingerprintOn) }
    var checksOn by remember { mutableStateOf(gate.pinCheck.on) }
    NavRow("Change PIN", onClick = {
        scope.launch {
            val req = PadRequest(PadKind.ACTION, "Change PIN", pinOnly = true)
            val key = gate.request(req) ?: return@launch
            if (req.byReset) return@launch key.close()
            model.holdSetPinKey(key)
            nav.push(Route.SetPin(Route.SetPinPurpose.CHANGE))
        }
    }, leading = { RowTile(Icons.Keypad) })
    if (gate.biometricReady()) {
        ToggleRow("Fingerprint unlock", fpOn, { on ->
            scope.launch {
                if (!on) {
                    gate.turnFingerprintOff()
                } else {
                    gate.unlock("Fingerprint unlock")?.use { k -> gate.offerFingerprint(activity, k) }
                }
                fpOn = gate.fingerprintOn
            }
        }, leading = { RowTile(Icons.Fingerprint) })
    }
    if (fpOn && !lockOff) {
        ToggleRow("PIN checks", checksOn, { on ->
            scope.launch {
                if (on || gate.unlockByPin("PIN checks")?.also { it.close() } != null) {
                    gate.setChecksOn(on)
                    checksOn = on
                }
            }
        }, leading = { RowTile(Icons.CheckCircle) })
    }
}
