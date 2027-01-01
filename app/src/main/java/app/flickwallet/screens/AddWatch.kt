package app.flickwallet.screens

import android.app.Activity
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.R
import app.flickwallet.core.ChainKind
import app.flickwallet.data.store.WatchTarget
import app.flickwallet.model.AppModel
import app.flickwallet.model.AppText
import app.flickwallet.model.DebugEndpoints
import app.flickwallet.model.WatchCheck
import app.flickwallet.model.WatchChecks
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.CoinIcon
import app.flickwallet.ui.FlickTextField
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Heading
import app.flickwallet.ui.Icon
import app.flickwallet.ui.IconButton
import app.flickwallet.ui.Icons
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.Screen
import app.flickwallet.ui.Section
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.address
import app.flickwallet.ui.colors
import app.flickwallet.ui.shortAddress
import kotlinx.coroutines.launch

object WatchTags {
    const val FIELD = "watch-field"
    const val CARD = "watch-network"
    const val MESSAGE = "watch-message"
    const val CONTINUE = "watch-continue"
    const val WELCOME = "welcome-watch"
    const val ADD_CARD = "add-wallet-watch"
}

internal fun watchNetwork(chain: ChainKind): Pair<String, String> = when (chain) {
    ChainKind.BTC -> "Bitcoin" to "BTC"
    ChainKind.ETH -> "Ethereum" to "ETH"
    ChainKind.TRON -> "Tron" to "TRX"
    ChainKind.SOLANA -> "Solana" to "SOL"
    ChainKind.BNB -> error("no BNB watch-only wallet")
}

@Composable
fun AddWatchScreen(nav: Nav, model: AppModel, activity: Activity, first: Boolean) {
    var text by remember { mutableStateOf("") }
    var check by remember { mutableStateOf<WatchCheck>(WatchCheck.Nothing) }
    var secretLine by remember { mutableStateOf<String?>(null) }
    var focused by rememberSaveable { mutableStateOf(false) }
    val scan = remember { SendScanState() }
    val onScan = rememberScanTap(scan, activity)
    val title = AppText(R.string.watch_only_wallet)
    fun set(t: String) {
        text = t
        secretLine = null
    }
    LaunchedEffect(text) {
        val c = model.checkWatch(text)
        if (c is WatchCheck.Refused && c.clear) {
            text = ""
            secretLine = c.line
            check = WatchCheck.Nothing
        } else if (text.isNotEmpty() || secretLine == null) {
            check = c
        }
    }
    val target = (check as? WatchCheck.Ok)?.target
    val error = secretLine ?: (check as? WatchCheck.Refused)?.line
    Screen(
        pane = title,
        onBack = { model.watchDraft.value = null; nav.back() },
        bottom = {
            PrimaryButton(
                AppText(R.string.action_continue),
                {
                    val t = target ?: return@PrimaryButton
                    if (nav.top !is Route.AddWatch) return@PrimaryButton
                    model.watchDraft.value = t
                    model.walletNameDraft.value = ""
                    nav.push(Route.NameWatch(first))
                },
                Modifier.fillMaxWidth().testTag(WatchTags.CONTINUE),
                enabled = target != null,
            )
        },
    ) {
        Section {
            Heading(title)
            Gap(24.dp)
            WatchField(text, ::set, error, focused, { focused = it }, activity, onScan, WatchChecks.accountKeyPrefix(model.coreNetwork))
            ScanDeniedLine(scan, activity)
            if (error != null) {
                Gap(8.dp)
                Row(Modifier.testTag(WatchTags.MESSAGE).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.Top) {
                    Icon(Icons.Alert, colors.danger, 20.dp)
                    Spacer(Modifier.width(8.dp))
                    Txt(error, T.uiRegular, colors.danger)
                }
            }
            if (target != null) {
                Gap(12.dp)
                NetworkCard(target)
            }
        }
    }
    if (scan.open) {
        ScannerWindow({ scan.open = false }) { scanned ->
            scan.open = false
            set(scanned.trim().removePrefix("bitcoin:").substringBefore('?'))
            null
        }
    }
}

@Composable
private fun WatchField(
    text: String,
    onText: (String) -> Unit,
    error: String?,
    focused: Boolean,
    onFocus: (Boolean) -> Unit,
    activity: Activity,
    onScan: () -> Unit,
    keyPrefix: String,
) {
    val label = AppText(R.string.watch_field_label)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).sendBox(focused, error != null, colors)
            .testTag(WatchTags.FIELD).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (text.isEmpty()) Txt(AppText(R.string.watch_field_hint, keyPrefix), T.body, colors.ink3, maxLines = 1)
            FlickTextField(
                text, onText,
                Modifier.fillMaxWidth().heightIn(min = 48.dp).onFocusChanged { onFocus(it.isFocused) }.semantics {
                    contentDescription = label
                    if (error != null) error(error)
                },
                textStyle = T.body.address().copy(color = colors.ink),
                singleLine = true,
                visualTransformation = if (!focused && text.length > 20) ShortText else androidx.compose.ui.text.input.VisualTransformation.None,
                decorationBox = { inner -> Box(contentAlignment = Alignment.CenterStart) { inner() } },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
            )
        }
        Spacer(Modifier.width(8.dp))
        if (text.isEmpty()) {
            PastePill {
                onText(activity.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(activity)?.toString()?.trim().orEmpty())
            }
        } else {
            IconButton(Icons.Close, AppText(R.string.watch_clear), { onText("") })
        }
        Spacer(Modifier.width(8.dp))
        ScanButton(onScan)
    }
}

private object ShortText : androidx.compose.ui.text.input.VisualTransformation {
    override fun filter(text: androidx.compose.ui.text.AnnotatedString): androidx.compose.ui.text.input.TransformedText {
        val short = shortAddress(text.text)
        val map = object : androidx.compose.ui.text.input.OffsetMapping {
            override fun originalToTransformed(offset: Int) = offset.coerceAtMost(short.length)
            override fun transformedToOriginal(offset: Int) = offset.coerceAtMost(text.length)
        }
        return androidx.compose.ui.text.input.TransformedText(androidx.compose.ui.text.AnnotatedString(short), map)
    }
}

@Composable
private fun NetworkCard(target: WatchTarget) {
    val (name, symbol) = watchNetwork(target.chain)
    val cover = when {
        target.chain != ChainKind.BTC -> null
        target.accountKey -> AppText(R.string.watch_whole_account)
        else -> AppText(R.string.watch_this_address_only)
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).sendBox(false, false, colors).testTag(WatchTags.CARD)
            .clearAndSetSemantics { contentDescription = listOfNotNull(name, cover).joinToString(", ") }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoinIcon(symbol, size = 40.dp)
        Spacer(Modifier.width(16.dp))
        Txt(name, T.body, colors.ink, Modifier.weight(1f))
        cover?.let { Txt(it, T.body, colors.ink2) }
    }
}

@Composable
fun NameWatchScreen(nav: Nav, model: AppModel, first: Boolean) {
    val target by model.watchDraft.collectAsStateWithLifecycle()
    val text by model.walletNameDraft.collectAsStateWithLifecycle()
    val state = rememberNamingState(model, text)
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf<String?>(null) }
    val title = AppText(R.string.watch_only_wallet)
    if (target == null) {
        LaunchedEffect(Unit) { nav.back() }
        return
    }
    Screen(
        pane = title,
        onBack = { model.walletNameDraft.value = ""; nav.back() },
        bottom = {
            PrimaryButton(
                AppText(R.string.add_wallet),
                {
                    val t = target ?: return@PrimaryButton
                    if (state?.ok != true || saving) return@PrimaryButton
                    if (first && !DebugEndpoints.noAuthVault) {
                        nav.push(Route.SetPin(Route.SetPinPurpose.WATCH))
                        return@PrimaryButton
                    }
                    saving = true
                    scope.launch {
                        try {
                            when (val r = model.addWatchNow(t, text)) {
                                AppModel.SaveResult.Ok -> {
                                    model.walletNameDraft.value = ""
                                    nav.reset(Route.Home)
                                    model.watchDraft.value = null
                                }
                                is AppModel.SaveResult.Failed -> failed = r.message
                                AppModel.SaveResult.Cancelled -> Unit
                            }
                        } finally {
                            saving = false
                        }
                    }
                },
                Modifier.fillMaxWidth().testTag(NamingTags.SUBMIT),
                enabled = state?.ok == true && !saving,
            )
        },
    ) {
        Section {
            Heading(title)
            Gap(24.dp)
        }
        WalletNameStep(text, { model.walletNameDraft.value = it; failed = null }, state)
        failed?.let {
            Section {
                Gap(8.dp)
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Alert, colors.danger, 20.dp)
                    Spacer(Modifier.width(8.dp))
                    Txt(it, T.uiRegular, colors.danger)
                }
            }
        }
    }
}
