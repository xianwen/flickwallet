package app.flickwallet.screens

import app.flickwallet.nav.openRekey
import app.flickwallet.nav.openPhraseView
import app.flickwallet.ui.SecondaryButton
import app.flickwallet.ui.PrimaryButton
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay
import app.flickwallet.Clipboard
import app.flickwallet.R
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.Snack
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.flickwallet.BuildConfig
import app.flickwallet.auth.Auth
import app.flickwallet.model.AppModel
import app.flickwallet.model.AppText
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
    const val REMOVE_BLOCKED_GONE = "remove-blocked-gone"

    const val REMOVE_BLOCKED_PENDING = "remove-blocked-pending"

    const val VERSION = "settings-version"
    const val FINALITY = "settings-finality-sheet"
    const val LOCK_SHEET = "settings-lock-sheet"
    const val ASSETS_CARD = "settings-assets-card"
    const val WALLETS_CARD = "settings-wallets-card"
    const val GENERAL_CARD = "settings-general-card"
    const val ADVANCED_CARD = "settings-advanced-card"
    const val ABOUT_CARD = "settings-about-card"
    const val CONTACT = "settings-contact"
    const val CONTACT_COPIED = "settings-contact-copied"
    const val CONTACT_MANUAL = "settings-contact-manual"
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
    val groupList by model.walletGroups.collectAsStateWithLifecycle()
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
    val title = AppText(R.string.settings_title)
    Screen(pane = title, title = title, onBack = { nav.back() }) {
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
            onDebug = { nav.push(Route.Debug) },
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
        Sheet(AppText(R.string.settings_app_lock), onClose = { lockSheet = false }) {
            Box(Modifier.testTag(SettingsTags.LOCK_SHEET)) {
                RadioGroup(AppText(R.string.settings_app_lock), LockTimeout.entries, lock, { t ->
                    if (t.ms <= lock.ms) {
                        lock = t
                        model.setLockTimeout(t)
                        lockSheet = false
                    } else {
                        lockSheet = false
                        scope.launch {
                            if (model.promptPresence(activity, AppText(R.string.settings_change_app_lock)) is Auth.Result.Ok) {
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
            Sheet(FinalityRows.TITLE, onClose = { finalitySheet = false }) {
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
    onDebug: () -> Unit = {},
    pinRows: @Composable () -> Unit = {},
    updateRows: (@Composable () -> Unit)? = null,
) {
    Gap(16.dp)
    Card(tag = SettingsTags.ASSETS_CARD) {
        NavRow(AppText(R.string.settings_assets), assetsValue, onClick = onAssets, leading = { RowTile(Icons.Assets) })
    }
    if (wallets.isNotEmpty()) {
        GroupTitle(AppText(R.string.settings_wallets))
        Card(tag = SettingsTags.WALLETS_CARD) {
            wallets.forEach { (id, name) ->
                val l = SettingsWallets.letter(name)
                NavRow(name, onClick = { onWallet(id) }, leading = { if (l != null) RowTile(l) else RowTile(Icons.Wallet) })
            }
            NavRow(AppText(R.string.add_wallet), onClick = onAddWallet, leading = { RowTile(Icons.Plus) })
        }
    }
    GroupTitle(AppText(R.string.settings_general))
    Card(tag = SettingsTags.GENERAL_CARD) {
        notifications()
        NavRow(AppText(R.string.settings_app_lock), lock, onClick = onLock, leading = { RowTile(Icons.Lock) })
        pinRows()
    }
    GroupTitle(AppText(R.string.settings_advanced))
    Card(tag = SettingsTags.ADVANCED_CARD) {
        val tone = SettingsWallets.endpointsTone(health)
        NavRow(
            AppText(R.string.servers_title), health.text, onClick = onEndpoints,
            valueColor = when (tone) {
                TileTone.Accent -> colors.ink2
                TileTone.Danger -> colors.danger
                TileTone.Warn -> colors.warn
            },
            leading = { RowTile(Icons.Endpoints, tone) },
        )
        NavRow(AppText(R.string.diag_title), onClick = onDebug, leading = { RowTile(Icons.Gear) })
    }
    var contact by remember { mutableStateOf<AboutContact.Result?>(null) }
    var contactTap by remember { mutableIntStateOf(0) }
    GroupTitle(stringResource(R.string.about_title))
    Card(tag = SettingsTags.ABOUT_CARD) {
        val context = LocalContext.current
        ContactRow(onClick = {
            contact = AboutContact.open(context)
            contactTap++
        })
        updateRows?.invoke()
        VersionRow(onLongPress = onVersionLongPress)
    }
    ContactFallback(contact, contactTap, onDone = { contact = null })
}

internal object AboutContact {
    const val COPIED_MS = 4_000L

    enum class Result {
        OPENED,
        COPIED,
        MANUAL,
    }

    fun intent(address: String): Intent = Intent(Intent.ACTION_SENDTO, "mailto:$address".toUri())

    fun open(
        context: Context,
        start: (Intent) -> Unit = { i ->
            context.startActivity(if (context is Activity) i else i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        },
        copy: (label: String, value: String) -> Unit = { label, value -> Clipboard.copyText(context, label, value) },
    ): Result {
        val address = context.getString(R.string.about_contact_address)
        try {
            start(intent(address))
            return Result.OPENED
        } catch (_: ActivityNotFoundException) {
        } catch (_: RuntimeException) {
            return Result.MANUAL
        }
        return try {
            copy(context.getString(R.string.about_contact_clip_label), address)
            Result.COPIED
        } catch (_: RuntimeException) {
            Result.MANUAL
        }
    }

    val Mail: ImageVector = ImageVector.Builder("mail", 24.dp, 24.dp, 24f, 24f).apply {
        listOf(
            "M5 5.5 H19 A1.5 1.5 0 0 1 20.5 7 V17 A1.5 1.5 0 0 1 19 18.5 H5 A1.5 1.5 0 0 1 3.5 17 V7 A1.5 1.5 0 0 1 5 5.5 Z",
            "M4 7 L12 13 L20 7",
        ).forEach { d ->
            addPath(
                PathParser().parsePathString(d).toNodes(),
                stroke = SolidColor(Color.Black), strokeLineWidth = Shapes.iconStroke,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()
}

@Composable
internal fun ContactRow(onClick: () -> Unit) {
    NavRow(
        stringResource(R.string.about_contact), onClick = onClick, chevron = false,
        leading = { RowTile(AboutContact.Mail) },
        modifier = Modifier.testTag(SettingsTags.CONTACT),
    )
}

@Composable
internal fun ContactFallback(result: AboutContact.Result?, tap: Int, onDone: () -> Unit) {
    app.flickwallet.ui.SnackSlot(result.takeIf { it == AboutContact.Result.COPIED }) {
        Column {
            Gap(26.dp)
            Section { Snack(stringResource(R.string.about_contact_copied), Modifier.testTag(SettingsTags.CONTACT_COPIED)) }
        }
    }
    when (result) {
        AboutContact.Result.COPIED -> {
            LaunchedEffect(result, tap) {
                delay(AboutContact.COPIED_MS)
                onDone()
            }
        }
        AboutContact.Result.MANUAL -> {
            Gap(26.dp)
            Section {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(colors.snackBg)
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(SettingsTags.CONTACT_MANUAL),
                ) {
                    Txt(stringResource(R.string.about_contact_manual), T.uiRegular, colors.snackInk)
                    SelectionContainer { Txt(stringResource(R.string.about_contact_address), T.uiRegular, colors.snackInk) }
                }
            }
        }
        AboutContact.Result.OPENED, null -> Unit
    }
}

@Composable
internal fun VersionRow(onLongPress: () -> Unit) {
    var dialog by remember { mutableStateOf(false) }
    val build = stringResource(R.string.settings_build_label).ifEmpty { null }
    NavRow(
        stringResource(R.string.about_version), value = if (build == null) BuildConfig.VERSION_NAME else null,
        sub = build, onClick = null, chevron = false,
        leading = { RowTile(Icons.Info) },
        modifier = Modifier.testTag(SettingsTags.VERSION)
            .combinedClickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.about_version_open),
                onLongClickLabel = stringResource(R.string.about_finality_check),
                onLongClick = onLongPress,
                onClick = { dialog = true },
            ),
    )
    if (dialog) VersionDialog(onDismiss = { dialog = false }, build = build)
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
    val TITLE: String get() = AppText(R.string.finality_title)

    private val LABELS = mapOf(
        "At" to R.string.finality_at, "Wallet" to R.string.finality_account, "Mode" to R.string.finality_mode,
        "Endpoint" to R.string.finality_endpoint, "Finalized" to R.string.finality_finalized,
        "Canonical" to R.string.finality_canonical, "Rows" to R.string.finality_rows, "Head" to R.string.finality_head,
    )

    fun of(evidence: String): List<Pair<String, String>> = evidence.lines().mapNotNull { line ->
        val i = line.indexOf(": ")
        if (i <= 0) return@mapNotNull null
        val stored = line.substring(0, i).trim()
        val label = LABELS[stored]?.let { AppText(it) } ?: stored
        val raw = line.substring(i + 2).trim()
        val value = if (raw.substringBefore(' ').all { it.isLetter() || it == '-' }) raw.replaceFirstChar { it.uppercaseChar() } else raw
        label to value
    }
}

@Composable
fun WalletScreen(nav: Nav, model: AppModel, activity: Activity, groupId: Long) {
    val groupList by model.walletGroups.collectAsStateWithLifecycle()
    val list by model.walletList.collectAsStateWithLifecycle()
    val sheetRows by model.sheetRows.collectAsStateWithLifecycle()
    val group = groupList.firstOrNull { it.id == groupId }
    val name = group?.name ?: list.firstOrNull { it.groupId == groupId }?.name ?: ""
    var confirm by remember { mutableStateOf(false) }
    var needsTyping by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(false) }
    var removeFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Screen(pane = name.ifEmpty { AppText(R.string.wallet_screen_pane) }, title = name, onBack = { nav.back() }) {
        Gap(8.dp)
        Card {
            NavRow(AppText(R.string.wallet_rename), onClick = { nav.push(Route.Rename(groupId)) })
            if (group?.watch != true) NavRow(AppText(R.string.recovery_phrase), onClick = { model.knownGoneAccount(groupId)?.let { openKeyChanged(nav, model, it) } ?: nav.openPhraseView(groupId) })
            var stranded by remember { mutableStateOf(false) }
            LaunchedEffect(list) { stranded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { model.walletAccounts(groupId).any { model.gate.stranded(it.id) } } }
            if (!stranded) NavRow(AppText(R.string.wallet_remove), onClick = {
                pending = false
                removeFailed = false
                scope.launch {
                    if (model.promptPresence(activity, AppText(R.string.wallet_remove_named, name)) is Auth.Result.Ok) {
                        needsTyping = model.walletHasFunds(groupId) || model.walletHasSendInProgress(groupId)
                        confirm = true
                    }
                }
            }, titleColor = colors.danger, chevron = false)
        }
        app.flickwallet.ui.SnackSlot(if (pending) Unit else null) {
            Column {
                Gap(12.dp)
                Section { Snack(AppText(R.string.wallet_remove_pending), Modifier.testTag(SettingsTags.REMOVE_BLOCKED_PENDING)) }
            }
        }
        if (removeFailed) {
            Gap(12.dp)
            Section {
                Txt(
                    AppText(R.string.wallet_remove_failed), T.uiRegular, colors.danger,
                    Modifier.semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }.testTag("wallet-remove-failed"),
                )
            }
        }
    }
    if (confirm) {
        val members = model.walletAccounts(groupId)
        val only = list.filter { it.saved }.all { it.groupId == groupId }
        val body = AppText(if (only) R.string.wallet_remove_only_body else R.string.wallet_remove_body)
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
                        AppModel.RemoveResult.AlreadyGone -> { model.noteWalletGone(); nav.reset(Route.Home) }
                        AppModel.RemoveResult.OtherWalletPending -> pending = true
                        AppModel.RemoveResult.NotRemoved -> removeFailed = true
                    }
                }
            },
            onCancel = { confirm = false },
        )
    }
}

@Composable
fun PhraseViewScreen(nav: Nav, model: AppModel, activity: Activity, groupId: Long? = null) {
    val groups by model.walletGroups.collectAsStateWithLifecycle()
    val w by model.wallet.collectAsStateWithLifecycle()
    val walletName = groupId?.let { g -> groups.firstOrNull { it.id == g }?.name }
    val lead = when {
        walletName != null -> AppText(R.string.phrase_lead_named, walletName)
        w == null -> AppText(R.string.phrase_lead_plain)
        w!!.index > 0 -> AppText(R.string.phrase_lead_account, w!!.index + 1)
        else -> AppText(R.string.phrase_lead_named, w!!.name)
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
    nav.openRekey()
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
    val WARNING: String get() = AppText(R.string.phrase_gate_warning)
    val ADVICE: String get() = AppText(R.string.phrase_gate_advice)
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
            pane = AppText(R.string.recovery_phrase),
            onBack = onLeave,
            bottom = { PrimaryButton(AppText(R.string.action_done), onLeave, Modifier.fillMaxWidth().testTag(PhraseGateTags.DONE)) },
        ) {
            Section {
                Heading(AppText(R.string.recovery_phrase))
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
        pane = AppText(R.string.phrase_gate_title),
        onBack = onLeave,
        bottom = {
            PrimaryButton(AppText(R.string.phrase_gate_show), {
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
            SecondaryButton(AppText(R.string.action_cancel), onLeave, Modifier.fillMaxWidth().testTag(PhraseGateTags.CANCEL), enabled = !asking)
        },
    ) {
        Section {
            Heading(AppText(R.string.phrase_gate_title), modifier = Modifier.testTag(PhraseGateTags.WARNING))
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

internal object AssetsSubtitle {
    fun of(pref: AssetSort.Pref?, under: Map<AssetId, Boolean>?): String? {
        pref ?: return null
        val n = if (under == null) pref.hidden.size else AssetSort.visibility(pref, under).values.count { it == AssetSort.Seen.HIDDEN || (it == AssetSort.Seen.UNDER_ONE && !pref.showZero) }
        return when { n == 1 -> AppText(R.string.settings_assets_hidden_one); n > 1 -> AppText(R.string.settings_assets_hidden, n); else -> null }
    }
}


@Composable
private fun PinRows(nav: Nav, model: AppModel, activity: Activity, lockOff: Boolean) {
    val gate = model.gate
    val scope = rememberCoroutineScope()
    var fpOn by remember { mutableStateOf(gate.fingerprintOn) }
    var checksOn by remember { mutableStateOf(gate.pinCheck.on) }
    NavRow(AppText(R.string.settings_change_pin), onClick = {
        scope.launch {
            val req = PadRequest(PadKind.ACTION, AppText(R.string.settings_change_pin), pinOnly = true)
            val key = gate.request(req) ?: return@launch
            if (req.byReset) return@launch key.close()
            model.holdSetPinKey(key)
            nav.push(Route.SetPin(Route.SetPinPurpose.CHANGE))
        }
    }, leading = { RowTile(Icons.Keypad) })
    if (gate.biometricReady()) {
        ToggleRow(AppText(R.string.settings_fingerprint_unlock), fpOn, { on ->
            scope.launch {
                if (!on) {
                    gate.turnFingerprintOff()
                } else {
                    gate.unlock(AppText(R.string.settings_fingerprint_unlock))?.use { k -> gate.offerFingerprint(activity, k) }
                }
                fpOn = gate.fingerprintOn
            }
        }, leading = { RowTile(Icons.Fingerprint) })
    }
    if (fpOn && !lockOff) {
        ToggleRow(AppText(R.string.settings_pin_checks), checksOn, { on ->
            scope.launch {
                if (on || gate.unlockByPin(AppText(R.string.settings_pin_checks))?.also { it.close() } != null) {
                    gate.setChecksOn(on)
                    checksOn = on
                }
            }
        }, leading = { RowTile(Icons.CheckCircle) })
    }
}
