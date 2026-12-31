package app.flickwallet.screens

import app.flickwallet.R
import app.flickwallet.model.AppText
import app.flickwallet.data.health.HostState

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.flickwallet.core.ChainKind
import app.flickwallet.model.AppModel
import app.flickwallet.model.BtcServerSetup
import app.flickwallet.model.BtcServerSetup.Outcome
import app.flickwallet.model.OwnBtcServer
import app.flickwallet.model.RpcServerSetup
import app.flickwallet.model.ServerList
import app.flickwallet.nav.Nav
import app.flickwallet.ui.ConfirmDialog
import app.flickwallet.ui.Gap
import app.flickwallet.ui.LinkButton
import app.flickwallet.ui.LoadingArc
import app.flickwallet.ui.Note
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.Screen
import app.flickwallet.ui.SecondaryButton
import app.flickwallet.ui.Section
import app.flickwallet.ui.Snack
import app.flickwallet.ui.SnackSlot
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

import app.flickwallet.Clipboard
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.Sheet
@Composable
fun BtcServerScreen(nav: Nav, model: AppModel) {
    val saved by model.ownBtc.collectAsStateWithLifecycle()
    val changed by model.ownBtcCertChanged.collectAsStateWithLifecycle()
    val unreadable by model.ownBtcUnreadable.collectAsStateWithLifecycle()
    model.btcServers.changes.collectAsStateWithLifecycle().value
    val online by model.online.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    var editing by remember { mutableStateOf(saved == null && !unreadable) }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<BtcServerSetup.Failure?>(null) }
    var justConnected by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var connectingTo by remember { mutableStateOf<String?>(null) }
    var ask by remember { mutableStateOf<Outcome?>(null) }
    var confirmPublic by remember { mutableStateOf(false) }
    var forgot by remember { mutableStateOf<String?>(null) }
    var help by remember { mutableStateOf<Int?>(null) }

    DisposableEffect(Unit) { onDispose { job?.cancel() } }

    fun startEdit(s: OwnBtcServer?) {
        host = s?.host ?: ""
        port = s?.port?.toString() ?: ""
        result = null
        ask = null
        editing = true
    }

    fun connect(pin: String? = null, plainOk: Boolean = false, onlyPort: Int? = null) {
        host = BtcServerSetup.stripScheme(host).let { if (it != host.trim()) it else host }
        val err = BtcServerSetup.fieldProblem(host, port, online)
        if (err != null) {
            result = BtcServerSetup.Failure.of(err)
            return
        }
        val (h, ports) = BtcServerSetup.target(host, port) ?: return
        focus.clearFocus()
        result = null
        ask = null
        connectingTo = h
        job = scope.launch {
            val o = withContext(Dispatchers.IO) {
                BtcServerSetup.connect(BtcServerSetup.RealProbe(model.coreNetwork), model.coreNetwork, h, onlyPort?.let { listOf(it) } ?: ports, pin, plainOk)
            }
            connectingTo = null
            when (o) {
                is Outcome.Connected -> {
                    model.saveOwnBtc(o.server)
                    justConnected = true
                    editing = false
                }
                is Outcome.Failed -> result = BtcServerSetup.Failure.of(o)
                is Outcome.AskCert, is Outcome.AskPlain -> ask = o
            }
        }
    }

    val s = saved
    LaunchedEffect(s == null, unreadable) { if (s == null && !unreadable) editing = true }
    val showUnreadable = s == null && unreadable && !editing && ask == null && connectingTo == null
    val stoppedSha = changed.takeIf { s?.on == true }
    val hosts by model.hostGroups.collectAsStateWithLifecycle()
    val ownStatus = s?.let { o -> hosts[ChainKind.BTC]?.own?.health?.takeIf { it.host == o.host } }
    val down = s?.on == true && stoppedSha == null && ownStatus?.state == HostState.State.DOWN
    val fs = LocalConfiguration.current.fontScale
    val imeBottom = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current)
    val gap = if (fs >= 1.3f && imeBottom > 0) 8.dp else 16.dp
    var fingerprintSeen by remember(ask, stoppedSha) { mutableStateOf(false) }

    Screen(
        pane = BtcServerSetup.TITLE, title = BtcServerSetup.TITLE,
        onBack = {
            job?.cancel()
            if (editing && (s != null || unreadable)) {
                editing = false
                result = null
                ask = null
            } else nav.back()
        },
        bottom = {
            SnackSlot(forgot) { h ->
                Column {
                    Snack(BtcServerSetup.forgot(h), BtcServerSetup.UNDO, { scope.launch { model.undoForgetOwnBtc(); forgot = null; editing = false } })
                    Gap(12.dp)
                }
            }
            when {
                connectingTo != null -> SecondaryButton(BtcServerSetup.CANCEL, { job?.cancel(); connectingTo = null }, Modifier.fillMaxWidth())
                ask is Outcome.AskCert -> {
                    val a = ask as Outcome.AskCert
                    if (!fingerprintSeen) { Txt(BtcServerSetup.SCROLL_FINGERPRINT, T.uiRegular, colors.ink2); Gap(8.dp) }
                    PrimaryButton(BtcServerSetup.TRUST, { connect(pin = a.sha256, onlyPort = a.port) }, Modifier.fillMaxWidth(), enabled = fingerprintSeen, disabledReason = BtcServerSetup.SCROLL_FINGERPRINT)
                    Gap(12.dp)
                    SecondaryButton(BtcServerSetup.NO_CANCEL, { ask = null }, Modifier.fillMaxWidth())
                }
                ask is Outcome.AskPlain -> {
                    val a = ask as Outcome.AskPlain
                    PrimaryButton(BtcServerSetup.CONNECT_ANYWAY, { connect(plainOk = true, onlyPort = a.port) }, Modifier.fillMaxWidth())
                    Gap(12.dp)
                    SecondaryButton(BtcServerSetup.CANCEL, { ask = null }, Modifier.fillMaxWidth())
                }
                editing -> {
                    PrimaryButton(BtcServerSetup.CONNECT, { connect() }, Modifier.fillMaxWidth(), enabled = host.isNotBlank(), disabledReason = RpcServerSetup.ENTER_FIRST)
                    if (s != null && s.on) Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
                        LinkButton(BtcServerSetup.keep(s.host), { editing = false; result = null })
                    }
                }
                showUnreadable -> {
                    PrimaryButton(BtcServerSetup.SET_UP_AGAIN, { startEdit(null) }, Modifier.fillMaxWidth())
                    Gap(12.dp)
                    SecondaryButton(BtcServerSetup.USE_PUBLIC_SERVERS, { confirmPublic = true }, Modifier.fillMaxWidth())
                }
                s != null && !s.on -> {
                    PrimaryButton(BtcServerSetup.CONNECT, { host = s.host; port = s.port.toString(); connect(pin = s.pin, plainOk = !s.tls, onlyPort = s.port) }, Modifier.fillMaxWidth())
                    Gap(4.dp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
                        LinkButton(BtcServerSetup.FORGET, { scope.launch { forgot = model.forgetOwnBtc(); startEdit(null) } }, colors.danger)
                    }
                }
                stoppedSha != null -> {
                    if (!fingerprintSeen) { Txt(BtcServerSetup.SCROLL_FINGERPRINT, T.uiRegular, colors.ink2); Gap(8.dp) }
                    SecondaryButton(BtcServerSetup.TRUST, { scope.launch { model.ownBtcTrustNew(stoppedSha) } }, Modifier.fillMaxWidth(), enabled = fingerprintSeen)
                    Gap(12.dp)
                    SecondaryButton(BtcServerSetup.USE_PUBLIC_SERVERS, { confirmPublic = true }, Modifier.fillMaxWidth())
                }
                down -> {
                    SecondaryButton(BtcServerSetup.TRY_NOW, { scope.launch { model.tryOwnBtcNow() } }, Modifier.fillMaxWidth())
                    Gap(12.dp)
                    SecondaryButton(BtcServerSetup.USE_PUBLIC_SERVERS, { confirmPublic = true }, Modifier.fillMaxWidth())
                }
                else -> SecondaryButton(BtcServerSetup.USE_PUBLIC_SERVERS, { confirmPublic = true }, Modifier.fillMaxWidth())
            }
        },
    ) {
        Section {
            if (showUnreadable) {
                StatusLine(ServerList.RowPill.STOPPED, BtcServerSetup.UNREADABLE)
                Gap(12.dp)
                Txt(BtcServerSetup.DOWN_TEXT, T.uiRegular, colors.ink2)
            } else if (ask is Outcome.AskCert) {
                val a = ask as Outcome.AskCert
                Txt(breakableHost(BtcServerSetup.address(a.host, a.port)), T.body, colors.ink)
                Gap(20.dp)
                Txt(if (a.changed) BtcServerSetup.CHANGED_QUESTION else BtcServerSetup.CERT_QUESTION, T.bodyMedium, colors.ink, Modifier.semantics { heading() })
                if (a.changed) {
                    Gap(4.dp)
                    Txt(BtcServerSetup.CHANGED_FAKE, T.uiRegular, colors.ink2)
                }
                HowToFind { help = a.port }
                Fingerprint(a.sha256) { fingerprintSeen = true }
            } else if (editing || ask != null || connectingTo != null) {
                val busy = connectingTo != null || ask != null
                val errorField = result?.field
                val hostError = errorField == BtcServerSetup.Field.HOST || errorField == BtcServerSetup.Field.BOTH
                val portError = errorField == BtcServerSetup.Field.PORT || errorField == BtcServerSetup.Field.BOTH
                val hostField = @Composable { m: Modifier ->
                    ServerField(BtcServerSetup.HOST_LABEL, host, { t ->
                        val (h, p) = BtcServerSetup.splitPaste(t, port)
                        host = h; port = p; result = null
                    }, m, error = hostError, placeholder = "node.example.com", enabled = !busy)
                }
                val portField = @Composable { m: Modifier ->
                    ServerField(BtcServerSetup.PORT_LABEL, port, { t -> port = t.filter { it.isDigit() }.take(5); result = null }, m, error = portError, number = true, placeholder = "50002", enabled = !busy)
                }
                if (fs >= 1.3f) {
                    hostField(Modifier.fillMaxWidth())
                    Gap(gap)
                    portField(Modifier.width(140.dp))
                } else Row {
                    hostField(Modifier.weight(1f))
                    Spacer(Modifier.width(12.dp))
                    portField(Modifier.width(120.dp))
                }
                connectingTo?.let { h ->
                    Row(Modifier.padding(top = 16.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
                        LoadingArc(Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Txt(BtcServerSetup.connecting(h), T.uiRegular, colors.ink2)
                    }
                }
                result?.let { ResultLine(it.text, danger = true) }
                when (val a = ask) {
                    is Outcome.AskPlain -> {
                        Gap(16.dp)
                        Note(BtcServerSetup.PLAIN_WARNING, colors.warnSoft, colors.warn, Icons.Alert)
                    }
                    else -> if (connectingTo == null && result == null) {
                        Gap(gap)
                        Txt(BtcServerSetup.ONLY_YOURS, T.uiRegular, colors.ink2)
                    }
                }
            } else if (s != null) {
                SavedServer(model, s, stoppedSha, down, ownStatus?.sinceMs, justConnected, onChange = { startEdit(s) }, onSeen = { fingerprintSeen = true }, onHelp = { help = s.port })
            }
        }
    }
    help?.let { p -> FingerprintHelp(p) { help = null } }
    if (confirmPublic) {
        ConfirmDialog(BtcServerSetup.CONFIRM_TITLE, null, BtcServerSetup.USE_PUBLIC_SERVERS, onConfirm = {
            confirmPublic = false
            justConnected = false
            scope.launch { model.ownBtcUsePublic() }
        }, onCancel = { confirmPublic = false })
    }
}

@Composable
private fun SavedServer(model: AppModel, s: OwnBtcServer, stoppedSha: String?, down: Boolean, sinceMs: Long?, justConnected: Boolean, onChange: () -> Unit, onSeen: () -> Unit, onHelp: () -> Unit) {
    val now = System.currentTimeMillis()
    when {
        !s.on -> Txt(BtcServerSetup.OFF, T.uiRegular, colors.ink2)
        stoppedSha != null -> StatusLine(ServerList.RowPill.STOPPED, HostState.Reason.CERT_CHANGED.words)
        down -> BtcServerSetup.downSince(sinceMs, now).let { StatusLine(ServerList.RowPill.DOWN, it, BtcServerSetup.downSaid(it)) }
        else -> Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { EncryptionLine(BtcServerSetup.encryption(s)) }
    }
    Gap(16.dp)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Txt(breakableHost(s.address), T.body, colors.ink, Modifier.weight(1f))
        LinkButton(BtcServerSetup.CHANGE, onChange)
    }
    when {
        stoppedSha != null -> {
            Gap(20.dp)
            Txt(BtcServerSetup.CHANGED_QUESTION, T.bodyMedium, colors.ink, Modifier.semantics { heading() })
            Gap(4.dp)
            Txt(BtcServerSetup.CHANGED_FAKE, T.uiRegular, colors.ink2)
            HowToFind(onHelp)
            Fingerprint(stoppedSha, onSeen)
        }
        down -> {
            Gap(12.dp)
            Txt(BtcServerSetup.DOWN_TEXT, T.uiRegular, colors.ink2)
        }
    }
    @Suppress("UNUSED_EXPRESSION") justConnected
}

@Composable
internal fun StatusLine(p: ServerList.RowPill, reason: String?, said: String? = null) {
    val sem = if (said != null) Modifier.clearAndSetSemantics { contentDescription = said } else Modifier.semantics(mergeDescendants = true) {}
    Row(verticalAlignment = Alignment.CenterVertically, modifier = sem) {
        StatusPill(p)
        if (reason != null) {
            Spacer(Modifier.width(10.dp))
            Txt(reason, T.uiRegular, colors.ink2)
        }
    }
}

@Composable
private fun HowToFind(onClick: () -> Unit) {
    Gap(4.dp)
    LinkButton(BtcServerSetup.HOW_TO_FIND, onClick, modifier = Modifier.offset(x = (-4).dp))
    Gap(8.dp)
}

@Composable
private fun FingerprintHelp(port: Int, onClose: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val command = BtcServerSetup.fingerprintCommand(port)
    Sheet(BtcServerSetup.HELP_TITLE, onClose) {
        Section {
            Gap(12.dp)
            Txt(
                BtcServerSetup.fingerprintCommandShown(port),
                T.uiRegular.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                colors.ink,
                Modifier.semantics { contentDescription = command },
            )
            Gap(16.dp)
            SecondaryButton(BtcServerSetup.HELP_COPY, { Clipboard.copyText(context, AppText(R.string.server_help_command_label), command) }, Modifier.fillMaxWidth())
            Gap(8.dp)
        }
    }
}

@Composable
private fun Fingerprint(sha256: String, onSeen: () -> Unit) {
    val lines = BtcServerSetup.fingerprintLines(sha256)
    Column(
        Modifier.fillMaxWidth()
            .clearAndSetSemantics { contentDescription = BtcServerSetup.fingerprintSaid(sha256) }
            .onGloballyPositioned { c ->
                if (c.size.height > 0 && c.boundsInWindow().height >= c.size.height - 1) onSeen()
            },
    ) {
        lines.forEach { Txt(it, T.body.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace), colors.ink, maxLines = 1) }
    }
}

@Composable
internal fun EncryptionLine(e: BtcServerSetup.Encryption) {
    Row(Modifier.semantics(mergeDescendants = true) {}) {
        Icon(
            if (e.warn) Icons.Alert else Icons.Lock,
            if (e.warn) colors.warn else colors.ink2, 20.dp, Modifier.padding(top = 1.dp),
        )
        Spacer(Modifier.width(12.dp))
        Txt(e.text, T.uiRegular, if (e.warn) colors.ink else colors.ink2)
    }
}
