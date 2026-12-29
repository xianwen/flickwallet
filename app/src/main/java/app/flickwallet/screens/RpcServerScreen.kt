package app.flickwallet.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.flickwallet.core.ChainKind
import app.flickwallet.model.AppModel
import app.flickwallet.model.BtcServerSetup
import app.flickwallet.model.RpcServerSetup
import app.flickwallet.model.RpcServerSetup.Prep
import app.flickwallet.model.ServerList
import app.flickwallet.nav.Nav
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

import app.flickwallet.data.health.HostState
import app.flickwallet.data.rpc.EndpointState
import app.flickwallet.ui.Icons
@Composable
fun RpcServerScreen(nav: Nav, model: AppModel, chain: ChainKind) {
    val e = model.ownRpc(chain) ?: return
    val online by model.online.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var text by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<RpcServerSetup.Result?>(null) }
    var connecting by remember { mutableStateOf(false) }
    var askPlain by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(e.ownHost == null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var forgot by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) { onDispose { job?.cancel() } }

    val host = e.ownHost
    LaunchedEffect(host == null) { if (host == null) editing = true }
    val replacing = editing && host != null && e.ownOn

    fun connect(plainOk: Boolean = false) {
        when (val p = RpcServerSetup.prepare(text, online, plainOk)) {
            is Prep.Bad -> { result = RpcServerSetup.Result(p.message, danger = true); return }
            Prep.Offline -> { result = RpcServerSetup.Result.OFFLINE; return }
            is Prep.AskPlain -> { result = null; askPlain = p.url; focus.clearFocus(); return }
            is Prep.Go -> {
                focus.clearFocus()
                result = null
                askPlain = null
                connecting = true
                job = scope.launch {
                    val o = withContext(Dispatchers.IO) { e.check(p.url) }
                    connecting = false
                    val fail = RpcServerSetup.failure(o, chain, e.pool::wrongNetwork)
                    if (fail != null) result = RpcServerSetup.Result(fail, danger = true) else {
                        e.saveOwn(p.url, e.probe(p.url))
                        editing = false
                        text = ""
                    }
                }
            }
        }
    }

    fun startEdit() { editing = true; text = ""; result = null; askPlain = null }

    Screen(
        pane = RpcServerSetup.title(chain), title = RpcServerSetup.title(chain),
        onBack = {
            job?.cancel()
            connecting = false
            if (editing && host != null) { editing = false; result = null; askPlain = null } else nav.back()
        },
        bottom = {
            SnackSlot(forgot) { h ->
                Column {
                    Snack(RpcServerSetup.forgot(h), BtcServerSetup.UNDO, { scope.launch { e.undoForget(); forgot = null; editing = false } })
                    Gap(12.dp)
                }
            }
            val down = e.ownOn && e.ownState().failedDown()
            when {
                connecting -> SecondaryButton(BtcServerSetup.CANCEL, { job?.cancel(); connecting = false }, Modifier.fillMaxWidth())
                askPlain != null -> {
                    PrimaryButton(BtcServerSetup.CONNECT_ANYWAY, { connect(plainOk = true) }, Modifier.fillMaxWidth())
                    Gap(12.dp)
                    SecondaryButton(BtcServerSetup.CANCEL, { askPlain = null }, Modifier.fillMaxWidth())
                }
                editing -> {
                    PrimaryButton(BtcServerSetup.CONNECT, { connect() }, Modifier.fillMaxWidth(), enabled = text.isNotBlank(), disabledReason = RpcServerSetup.ENTER_FIRST)
                    if (replacing && host != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        LinkButton(RpcServerSetup.keep(host), { editing = false; result = null })
                    }
                }
                !e.ownOn -> {
                    PrimaryButton(BtcServerSetup.CONNECT, { scope.launch { e.turnOn() } }, Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        LinkButton(BtcServerSetup.FORGET, { scope.launch { forgot = e.forget(); startEdit() } }, colors.danger)
                    }
                }
                else -> {
                    if (down) {
                        SecondaryButton(BtcServerSetup.TRY_NOW, { scope.launch { e.testNow() } }, Modifier.fillMaxWidth())
                        Gap(12.dp)
                    }
                    SecondaryButton(RpcServerSetup.USE_PUBLIC, { scope.launch { e.turnOff() } }, Modifier.fillMaxWidth())
                }
            }
        },
    ) {
        Section {
            if (editing || connecting || askPlain != null) {
                ServerField(
                    RpcServerSetup.URL_LABEL, text, { t -> text = t.trim(); result = null; askPlain = null },
                    error = result?.danger == true,
                    placeholder = RpcServerSetup.EXAMPLE, enabled = !connecting && askPlain == null,
                )
                if (connecting) {
                    Row(Modifier.padding(top = 16.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
                        LoadingArc(Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Txt(RpcServerSetup.CONNECTING, T.uiRegular, colors.ink2)
                    }
                }
                result?.let { ResultLine(it.text, danger = it.danger) }
                when {
                    askPlain != null -> {
                        Gap(16.dp)
                        Note(BtcServerSetup.PLAIN_WARNING, colors.warnSoft, colors.warn, Icons.Alert)
                    }
                    !connecting && result == null -> {
                        Gap(16.dp)
                        Txt(RpcServerSetup.HELP_FIRST, T.uiRegular, colors.ink2)
                    }
                }
            } else if (host != null) {
                val st = e.ownState()
                val down = e.ownOn && st.failedDown()
                when {
                    !e.ownOn -> Txt(RpcServerSetup.OFF, T.uiRegular, colors.ink2)
                    down -> BtcServerSetup.downSince(st?.lastErrorAtMs?.takeIf { it > 0 }, System.currentTimeMillis()).let { StatusLine(ServerList.RowPill.DOWN, it, BtcServerSetup.downSaid(it)) }
                    else -> androidx.compose.foundation.layout.Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                        EncryptionLine(BtcServerSetup.Encryption(if (e.ownPlain) BtcServerSetup.NOT_ENCRYPTED else BtcServerSetup.ENCRYPTED, warn = e.ownPlain))
                    }
                }
                Gap(16.dp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt(breakableHost(e.ownDisplay ?: host), T.body, colors.ink, Modifier.weight(1f))
                    LinkButton(BtcServerSetup.CHANGE, { startEdit() })
                }
                if (down) {
                    Gap(12.dp)
                    Txt(RpcServerSetup.DOWN, T.uiRegular, colors.ink2)
                }
            }
        }
    }
}

private fun EndpointState?.failedDown(): Boolean = this?.hostState()?.let {
    it.state == HostState.State.DOWN &&
        it.reason != HostState.Reason.WRONG_NETWORK && it.reason != HostState.Reason.BEHIND
} == true
