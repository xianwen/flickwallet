package app.flickwallet.screens

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.flickwallet.R
import app.flickwallet.diag.Diagnostics
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.Screen
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object LogDocument {
    val create = CreateDocument("text/plain")
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT)
    fun name(now: LocalDateTime) = "flick-wallet-logs-${stamp.format(now)}.txt"

    fun save(resolver: ContentResolver, uri: Uri?, text: String): Int? {
        if (uri == null) return null
        return try {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT)
            checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(text.toByteArray()) }
            R.string.diag_saved
        } catch (_: Exception) {
            R.string.diag_write_error
        }
    }
}

@Composable
internal fun DebugScreen(back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<Result<String>?>(null) }
    var message by remember { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { snapshot = runCatching { Diagnostics.snapshot(context) } }
    val text = snapshot?.getOrNull()
    val picker = rememberLauncherForActivityResult(LogDocument.create) { uri ->
        if (uri != null) {
            if (text == null) {
                message = R.string.diag_write_error
                return@rememberLauncherForActivityResult
            }
            saving = true
            scope.launch {
                message = withContext(Dispatchers.IO) { LogDocument.save(context.contentResolver, uri, text) }
                saving = false
            }
        }
    }
    DebugContent(snapshot, message, saving, back) {
        message = null
        try {
            picker.launch(LogDocument.name(LocalDateTime.now()))
        } catch (_: android.content.ActivityNotFoundException) {
            message = R.string.diag_write_error
        }
    }
}

@Composable
internal fun DebugContent(snapshot: Result<String>?, message: Int?, saving: Boolean, back: () -> Unit, export: () -> Unit) {
    val title = stringResource(R.string.diag_title)
    val text = snapshot?.getOrNull()
    Screen(pane = title, title = title, onBack = back, scroll = false, bottom = {
        if (message != null) {
            val color = if (message == R.string.diag_saved) colors.ink else colors.danger
            Txt(stringResource(message), T.meta, color, Modifier.padding(bottom = 8.dp))
        }
        PrimaryButton(stringResource(R.string.diag_export_logs), export, Modifier.fillMaxWidth(), enabled = !text.isNullOrBlank() && !saving)
    }) {
        val inset = Modifier.padding(horizontal = Shapes.gutter)
        if (text.isNullOrBlank()) {
            val status = when {
                snapshot == null -> R.string.diag_loading
                snapshot.isFailure -> R.string.diag_read_error
                else -> R.string.diag_empty
            }
            Txt(stringResource(status), T.body, colors.ink2, inset)
        } else {
            val lines = remember(text) { text.removeSuffix("\n").lines() }
            SelectionContainer {
                LazyColumn(inset, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(lines) { Txt(it, T.meta, colors.ink) }
                }
            }
        }
    }
}
