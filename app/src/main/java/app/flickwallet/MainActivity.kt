package app.flickwallet

import app.flickwallet.nav.openImport
import app.flickwallet.core.security.SecretWipe
import android.os.Build
import android.os.Bundle
import android.os.StrictMode
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import app.flickwallet.core.security.KeyVault
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.model.AppModel
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.screens.AddWalletScreen
import app.flickwallet.screens.NameWalletScreen
import app.flickwallet.screens.BackupScreen
import app.flickwallet.screens.CheckPhraseScreen
import app.flickwallet.screens.HomeScreen
import app.flickwallet.screens.ImportScreen
import app.flickwallet.screens.ImportConfirmScreen
import app.flickwallet.screens.LockScreen
import app.flickwallet.screens.ProvideUiWords
import app.flickwallet.screens.PhraseViewScreen
import app.flickwallet.screens.SettingsScreen
import app.flickwallet.screens.WelcomeScreen
import app.flickwallet.ui.FlickTheme

import app.flickwallet.data.format.Money
import app.flickwallet.data.format.Unsent
import app.flickwallet.data.format.VisibleRows
import app.flickwallet.data.store.TxStatus
import app.flickwallet.model.ActiveWallet
import app.flickwallet.model.DebugEndpoints
import app.flickwallet.model.LockTimeout
import app.flickwallet.model.SendText
import app.flickwallet.model.UnsentText
import app.flickwallet.nav.NavHost
import app.flickwallet.nav.rememberLast
import app.flickwallet.nav.secureFlag
import app.flickwallet.screens.ActivityScreen
import app.flickwallet.screens.AssetScreen
import app.flickwallet.screens.AssetsScreen
import app.flickwallet.screens.BtcServerScreen
import app.flickwallet.screens.ChainReviewScreen
import app.flickwallet.screens.EditAccountsScreen
import app.flickwallet.screens.KeysDifferScreen
import app.flickwallet.screens.WatchOnlyScreen
import app.flickwallet.screens.OutcomeScreen
import app.flickwallet.screens.PadHost
import app.flickwallet.screens.ReceiveListScreen
import app.flickwallet.screens.RekeyScreen
import app.flickwallet.screens.RenameScreen
import app.flickwallet.screens.ReviewScreen
import app.flickwallet.screens.RpcServerScreen
import app.flickwallet.screens.SendScreen
import app.flickwallet.screens.ServersScreen
import app.flickwallet.screens.SetPinRoute
import app.flickwallet.screens.TxDetailScreen
import app.flickwallet.screens.UpdateScreen
import app.flickwallet.screens.WalletScreen
import app.flickwallet.ui.LocalLeaving
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.Snack
class MainActivity : ComponentActivity() {
    private val app get() = application as FlickApp
    private val model: AppModel get() = app.model

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        app.republishNames()
        window.decorView.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        window.isNavigationBarContrastEnforced = false
        val startup = app.startup(50)
        run {
            val old = StrictMode.allowThreadDiskReads()
            try {
                model.checkMigration()
            } finally {
                StrictMode.setThreadPolicy(old)
            }
        }
        val nav = model.navFor(startup) {
            val old = StrictMode.allowThreadDiskReads()
            try {
                SecretWipe.hasStored(noBackupFilesDir, ActiveWallet.read(getSharedPreferences(FlickApp.PREFS, MODE_PRIVATE)))
            } finally {
                StrictMode.setThreadPolicy(old)
            }
        }
        nav.onChange = { runOnUiThread { applySecure(nav, idle = false) } }
        model.gate.beforePad = {
            nav.guardOverlay()
            applySecure(nav, idle = false, padComing = true)
        }
        applySecure(nav, idle = nav.idle)
        setContent {
            FlickTheme {
                ProvideUiWords {
                    AppContent(nav, model, this, startup, onLockChange = { runOnUiThread { applySecure(nav, idle = false) } }, onIdle = { idle -> runOnUiThread { applySecure(nav, idle) } })
                }
            }
        }
        if (savedInstanceState == null) model.openTapIntent(intent)
        val view = window.decorView
        view.viewTreeObserver.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
            var done = false
            override fun onDraw() {
                if (done) return
                done = true
                reportFullyDrawn()
                view.post {
                    view.viewTreeObserver.removeOnDrawListener(this)
                    model.afterFirstFrame()
                    model.startSnapshotWriter()
                }
            }
        })
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (BuildConfig.DEBUG) android.util.Log.d("FlickNotif", "onNewIntent action=${intent.action}")
        model.openTapIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        model.nav?.let { applySecure(it, idle = false) }
    }

    override fun onDestroy() {
        if (model.nav?.onChange != null) model.nav?.onChange = null
        super.onDestroy()
    }

    private fun applySecure(nav: Nav, idle: Boolean, padComing: Boolean = false) {
        val pinScreen = padComing || model.gate.pad.value != null || model.migrating.value || model.locked.value || nav.top is Route.SetPin
        window.setHideOverlayWindows(pinScreen)
        requestedOrientation = if (pinScreen) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (Build.VERSION.SDK_INT >= 34) window.decorView.setAccessibilityDataSensitive(if (pinScreen) android.view.View.ACCESSIBILITY_DATA_SENSITIVE_YES else android.view.View.ACCESSIBILITY_DATA_SENSITIVE_AUTO)
        when (secureFlag(nav, model.locked.value || padComing || model.gate.pad.value != null || model.migrating.value, DebugEndpoints.allowScreenshots, idle)) {
            true -> window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            false -> window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            null -> Unit
        }
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(model.lockTimeout == LockTimeout.OFF)
    }
}

internal fun followImport(nav: Nav, model: AppModel, step: app.flickwallet.model.WalletOnboarding.ImportStep?) {
    val working = (nav.top as? Route.Work)?.kind == Route.WorkKind.IMPORT
    when (step) {
        app.flickwallet.model.WalletOnboarding.ImportStep.Confirm -> {
            model.clearImportPastedClip()
            if (working) nav.replaceTop(Route.ImportConfirm)
        }
        is app.flickwallet.model.WalletOnboarding.ImportStep.Opened -> if (model.takeImportOpened() != null) {
            model.clearImportPastedClip()
            nav.reset(Route.Home)
        }
        is app.flickwallet.model.WalletOnboarding.ImportStep.Failed -> if (working) {
            model.consumeImportStep(step)
            model.noteImportNotice(step.message)
            nav.openImport(replace = true)
        }
        app.flickwallet.model.WalletOnboarding.ImportStep.Refused -> if (working) {
            model.consumeImportStep(step)
            model.noteImportNotice(app.flickwallet.model.AppText(R.string.import_refused))
            nav.openImport(replace = true)
        }
        else -> Unit
    }
}

@Composable
internal fun AppContent(nav: Nav, model: AppModel, activity: ComponentActivity, startup: Startup?, onLockChange: () -> Unit = {}, onIdle: (Boolean) -> Unit = {}) =
    model.Render(nav, activity, startup, onLockChange, onIdle)

internal val LocalPull = androidx.compose.runtime.compositionLocalOf<() -> Unit> { {} }

@Composable
internal fun AppScreens(nav: Nav, model: AppModel, activity: ComponentActivity, startup: Startup?,
    onLockChange: () -> Unit, onIdle: (Boolean) -> Unit) = with(activity) MainActivity@{
        val locked by model.locked.collectAsStateWithLifecycle()
        LaunchedEffect(locked) {
            if (locked) nav.settle()
            onLockChange()
        }
        val importStep by model.importStep.collectAsStateWithLifecycle()
        LaunchedEffect(importStep) { followImport(nav, model, importStep) }
        BackHandler(enabled = !locked && nav.stack.size > 1) { nav.back() }
        val migrating by model.migrating.collectAsStateWithLifecycle()
        if (migrating) {
            UpdateScreen(model, this@MainActivity)
            return@MainActivity
        }
        if (locked) {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.testTag(app.flickwallet.nav.ScreenTags.LOCKED)) {
                LockScreen(model, this@MainActivity)
            }
            return@MainActivity
        }
        val pad by model.gate.pad.collectAsStateWithLifecycle()
        LaunchedEffect(pad) { onLockChange() }
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
        androidx.compose.foundation.layout.Box(
            androidx.compose.ui.Modifier.fillMaxSize().then(
                if (pad != null) androidx.compose.ui.Modifier.clearAndSetSemantics {} else androidx.compose.ui.Modifier,
            ),
        ) {
        if (pad != null && nav.top.secrecy == app.flickwallet.nav.Secrecy.PHRASE_ENTRY) return@Box
        NavHost(nav, onIdle) { top ->
            val leaving = LocalLeaving.current
            when (top) {
                Route.Welcome -> WelcomeScreen(nav, model, this@MainActivity)
                is Route.SetPin -> SetPinRoute(nav, model, top.purpose, this@MainActivity)
                is Route.Backup if model.watchOnly(model.activeId) -> WatchOnlyScreen(nav, app.flickwallet.model.AppText(R.string.recovery_phrase), app.flickwallet.model.AppText(R.string.watch_only_no_phrase))
                is Route.CheckPhrase if model.watchOnly(model.activeId) -> WatchOnlyScreen(nav, app.flickwallet.model.AppText(R.string.recovery_phrase), app.flickwallet.model.AppText(R.string.watch_only_no_phrase))
                Route.Rekey if model.watchOnly(model.activeId) -> WatchOnlyScreen(nav, app.flickwallet.model.AppText(R.string.recovery_phrase), app.flickwallet.model.AppText(R.string.watch_only_no_phrase))
                is Route.PhraseView if model.watchGroup(top.groupId) -> WatchOnlyScreen(nav, app.flickwallet.model.AppText(R.string.recovery_phrase), app.flickwallet.model.AppText(R.string.watch_only_no_phrase))
                is Route.Send if model.watchOnly(model.activeId) -> WatchOnlyScreen(nav, app.flickwallet.model.AppText(R.string.send_title), app.flickwallet.model.AppText(R.string.watch_only_no_send))
                Route.Review if model.watchOnly(model.activeId) -> WatchOnlyScreen(nav, app.flickwallet.model.AppText(R.string.send_title), app.flickwallet.model.AppText(R.string.watch_only_no_send))
                Route.ChainReview if model.watchOnly(model.activeId) -> WatchOnlyScreen(nav, app.flickwallet.model.AppText(R.string.send_title), app.flickwallet.model.AppText(R.string.watch_only_no_send))
                is Route.Backup -> BackupScreen(nav, model, top.end)
                is Route.CheckPhrase -> CheckPhraseScreen(nav, model, top.end)
                Route.Rekey -> RekeyScreen(nav, model, this@MainActivity)
                Route.Import -> ImportScreen(nav, model, this@MainActivity)
                is Route.Work -> app.flickwallet.screens.WorkScreen(nav, model, top.kind)
                Route.ImportConfirm -> ImportConfirmScreen(nav, model)
                Route.Home -> HomeScreen(nav, model, startup?.snapshot, this@MainActivity)
                Route.Receive if !model.keysMatch(model.activeId) -> KeysDifferScreen(nav, app.flickwallet.model.AppText(R.string.receive))
                is Route.Send if !model.keysMatch(model.activeId) -> KeysDifferScreen(nav, app.flickwallet.model.AppText(R.string.send_title))
                Route.Receive -> ReceiveListScreen(nav, model)
                Route.BtcAddresses if !model.keysMatch(model.activeId) -> KeysDifferScreen(nav, app.flickwallet.model.AppText(R.string.receive))
                Route.BtcAddresses -> app.flickwallet.screens.BtcAddressesScreen(nav, model)
                Route.Settings -> SettingsScreen(nav, model, this@MainActivity)
                is Route.PhraseView -> PhraseViewScreen(nav, model, this@MainActivity, top.groupId)
                Route.Assets -> AssetsScreen(nav, model)
                is Route.Wallet -> WalletScreen(nav, model, this@MainActivity, top.groupId)
                is Route.Asset -> AssetScreen(nav, model, top.asset)
                Route.Activity -> ActivityScreen(nav, model)
                is Route.TxDetail -> TxDetailScreen(nav, model, this@MainActivity, top.id)
                Route.ChainReview -> rememberLast(model.chainFlow)?.let { ChainReviewScreen(nav, it, model) }
                is Route.Send -> {
                    if (leaving && model.sendPicker == null) return@NavHost
                    val picker = remember(top) { model.pickerFor(top) }
                    if (!leaving && (top.to != null || top.amount != null)) SideEffect { nav.replaceTop(top.copy(to = null, amount = null)) }
                    SendScreen(nav, model, picker, this@MainActivity, prefillAmount = top.amount)
                }
                Route.Review -> rememberLast(model.send)?.let { ReviewScreen(nav, it, this@MainActivity) }
                Route.Outcome -> rememberLast(model.send)?.let { f ->
                    val view by model.activityRows.collectAsStateWithLifecycle()
                    val rows = view.rows
                    val row = rows.firstOrNull { it.hash == f.hash && it.logIndex == -1L }
                    LaunchedEffect(row?.status) { f.followRow(row) }
                    val head by model.head.collectAsStateWithLifecycle()
                    val earlierMined = f.speedUpOf?.nonce?.let { n ->
                        rows.any { it.logIndex == -1L && it.nonce == n && (it.status == TxStatus.CONFIRMED || it.status == TxStatus.FINAL) }
                    } == true
                    OutcomeScreen(
                        nav, model, f, this@MainActivity, row?.let { app.flickwallet.model.TransactionStatusText.progress(it, head) },
                        onViewActivity = { nav.back(); model.endSend(); nav.popTo { it == Route.Home }; model.openActivity(nav) },
                        onDone = { nav.back(); model.endSend() },
                        earlierMined = earlierMined,
                        rowStatus = row?.status,
                        unsent = row?.let { r ->
                            Unsent.of(r, view.withPeers)?.let { st ->
                                UnsentText.of(
                                    r, st, speedUp = f.speedUpOf != null,
                                    sendAgainAllowed = !SendText.isMismatch(r.error) &&
                                        !VisibleRows.isRejectedSpeedUp(r, rows),
                                )
                            }
                        },
                        onSendAgain = {
                            val signed = f.sent
                            model.endSend()
                            if (signed != null) {
                                nav.replaceTop(Route.Send(signed.asset, signed.to, Money.input(signed.amount, signed.asset)))
                            } else {
                                nav.back()
                            }
                        },
                        onViewSend = { id -> nav.back(); model.endSend(); nav.push(Route.TxDetail(id)) },
                    )
                }
                Route.Debug -> app.flickwallet.screens.DebugScreen { nav.back() }
                Route.Endpoints -> ServersScreen(nav, model)
                is Route.OwnEndpoint -> RpcServerScreen(nav, model, top.chain)
                Route.OwnBtcServer -> BtcServerScreen(nav, model)
                is Route.Rename -> RenameScreen(nav, model, top.groupId)
                Route.EditAccounts -> EditAccountsScreen(nav, model, this@MainActivity)
                Route.AddWallet -> AddWalletScreen(nav, model, this@MainActivity)
                is Route.NameWallet -> NameWalletScreen(nav, model, this@MainActivity, top.first)
                is Route.AddWatch -> app.flickwallet.screens.AddWatchScreen(nav, model, this@MainActivity, top.first)
                is Route.NameWatch -> app.flickwallet.screens.NameWatchScreen(nav, model, top.first)
            }
        }
        }
        val wrongTries by model.gate.wrongTries.collectAsStateWithLifecycle()
        val offer by model.gate.offerPending.collectAsStateWithLifecycle()
        LaunchedEffect(offer, pad, nav.top, nav.idle) {
            if (offer != null && pad == null && nav.top == Route.Home && nav.idle) model.showPendingOffer(this@MainActivity)
        }
        val onHome = pad == null && nav.top == Route.Home
        var snackShown by androidx.compose.runtime.remember(wrongTries) { androidx.compose.runtime.mutableStateOf(false) }
        LaunchedEffect(wrongTries, onHome) {
            if (wrongTries == null) return@LaunchedEffect
            if (onHome) {
                snackShown = true
                kotlinx.coroutines.delay(4_000)
                model.gate.wrongTries.value = null
            } else if (snackShown) {
                model.gate.wrongTries.value = null
            }
        }
        if (onHome) app.flickwallet.ui.SnackSlot(
            wrongTries,
            androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomCenter).navigationBarsPadding()
                .padding(start = Shapes.gutter, end = Shapes.gutter, bottom = 96.dp),
        ) { n ->
            Snack(app.flickwallet.model.AppText(R.string.pin_wrong_tries, n))
        }
        val confirmed by model.confirmedSnack.collectAsStateWithLifecycle()
        if (pad == null && nav.top != Route.Home) app.flickwallet.ui.SnackSlot(
            confirmed,
            androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomCenter).navigationBarsPadding().imePadding()
                .padding(bottom = 96.dp),
        ) { n ->
            app.flickwallet.screens.ConfirmedSnack(app.flickwallet.notify.NotifyText.confirmed(n)) { model.dismissConfirmed() }
        }
        pad?.let { req ->
            androidx.compose.foundation.layout.Box(
                androidx.compose.ui.Modifier.fillMaxSize().pointerInput(req) {
                    awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
                },
            )
            PadHost(req, model, this@MainActivity)
        }
        }
}
