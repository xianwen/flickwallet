package app.flickwallet.screens

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import app.flickwallet.R
import app.flickwallet.data.model.AssetId
import app.flickwallet.model.Scan
import app.flickwallet.model.ScanPayload
import app.flickwallet.model.SendPicker
import app.flickwallet.model.SendScan
import app.flickwallet.ui.Icons
import app.flickwallet.ui.IconButton
import app.flickwallet.ui.ModalWindow
import app.flickwallet.ui.SecondaryButton
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Heading
import app.flickwallet.ui.colors

class SendScanState {
    var open by mutableStateOf(false)

    var denied by mutableStateOf(false)

    var blocked by mutableStateOf(false)

    var offerSettings by mutableStateOf(false)

    var ask by mutableStateOf<Scan.Target?>(null)

    var pending by mutableStateOf<Scan.Target?>(null)
}

@Composable
fun rememberScanTap(state: SendScanState, activity: Activity): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            state.denied = false
            state.open = true
        } else {
            state.denied = true
            state.blocked = !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
        }
    }
    return {
        state.offerSettings = false
        when {
            activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> {
                state.denied = false
                state.open = true
            }
            state.blocked -> {
                state.denied = true
                state.offerSettings = true
            }
            else -> launcher.launch(Manifest.permission.CAMERA)
        }
    }
}

@Composable
fun ScanButton(onClick: () -> Unit) {
    IconButton(Icons.Qr, stringResource(R.string.send_scan_qr), onClick, tint = colors.accentText)
}

@Composable
fun ScanDeniedLine(state: SendScanState, activity: Activity) {
    if (!state.denied) return
    Gap(8.dp)
    Txt(stringResource(R.string.send_scan_denied), T.uiRegular, colors.ink2)
    if (state.offerSettings) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            SecondaryButton(stringResource(R.string.send_scan_open_settings), {
                activity.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)),
                )
            })
        }
    }
}

@Composable
fun ScannerWindow(p: SendPicker, onClose: () -> Unit, onTarget: (Scan.Target) -> Unit) =
    ScannerWindow(onClose) { text ->
        when (val r = ScanPayload.read(text, p.network, p.asset)) {
            is Scan.Target -> if (p.chain != null && r.evmChain != null && p.chain != r.evmChain) {
                SendScan.refusal(Scan.Refused(app.flickwallet.model.ScanRefusal.OTHER_NETWORK), p.asset)
            } else { onTarget(r); null }
            is Scan.Refused -> SendScan.refusal(r, p.asset)
        }
    }

@Composable
fun ScannerWindow(onClose: () -> Unit, read: (String) -> String?) {
    var refusal by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var scan by remember { mutableStateOf<app.flickwallet.screens.QrScan?>(null) }
    val title = stringResource(R.string.send_scan_qr)
    ModalWindow(onDismiss = onClose) {
        Box(Modifier.fillMaxSize().background(Color.Black).semantics { paneTitle = title }) {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(h: SurfaceHolder) {
                                val q = QrScan(
                                    ctx,
                                    onText = { text ->
                                        read(text)?.let { line ->
                                            scan?.pause()
                                            refusal = line
                                        }
                                    },
                                    onFailure = { f ->
                                        if (f == QrScan.Failure.DENIED) onClose() else failed = true
                                    },
                                )
                                scan = q
                                q.start(h.surface)
                            }

                            override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

                            override fun surfaceDestroyed(h: SurfaceHolder) {
                                scan?.stop()
                                scan = null
                            }
                        })
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Box(Modifier.padding(4.dp)) { IconButton(Icons.Back, stringResource(R.string.ui_back), onClose, tint = Color.White) }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(240.dp).border(2.dp, Color.White, RoundedCornerShape(Shapes.sheet)))
                }
                val line = if (failed) stringResource(R.string.send_scan_camera_failed) else refusal
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (line != null) {
                        Txt(line, T.body.copy(textAlign = TextAlign.Center), Color.White)
                        if (!failed) {
                            Gap(16.dp)
                            SecondaryButton(stringResource(R.string.send_scan_again), {
                                refusal = null
                                scan?.resume()
                            })
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun UseAmountDialog(t: Scan.Target, asset: AssetId, onCancel: () -> Unit, onUse: () -> Unit) {
    val title = stringResource(R.string.send_scan_use_amount_title, t.amount.orEmpty(), asset.symbol)
    ModalWindow(onDismiss = onCancel) {
        Column(
            Modifier.padding(horizontal = 24.dp, vertical = 12.dp).fillMaxWidth()
                .background(colors.raised, RoundedCornerShape(Shapes.sheet)).padding(24.dp)
                .semantics { paneTitle = title },
        ) {
            Heading(title, T.title)
            Gap(24.dp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SecondaryButton(stringResource(R.string.action_cancel), onCancel, Modifier.weight(1f))
                SecondaryButton(stringResource(R.string.send_scan_use_amount), onUse, Modifier.weight(1f))
            }
        }
    }
}
