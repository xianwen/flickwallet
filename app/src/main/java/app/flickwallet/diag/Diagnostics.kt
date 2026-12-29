package app.flickwallet.diag

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import app.flickwallet.BuildConfig
import app.flickwallet.R
import app.flickwallet.data.diag.Diag
import app.flickwallet.data.diag.DiagFile
import app.flickwallet.model.AppText
import androidx.compose.ui.unit.dp
import app.flickwallet.ui.Card
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Icons
import app.flickwallet.ui.NavRow
import app.flickwallet.ui.RowTile
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object Diagnostics {
    private const val DIR = "diag"
    private const val EXPORT = "flick-notify-log.txt"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var ring: DiagFile? = null

    fun install(context: Context) {
        if (!BuildConfig.DIAGNOSTIC_LOGS) return
        val app = context.applicationContext
        val queue = Channel<String>(capacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        scope.launch {
            val file = DiagFile(File(app.filesDir, DIR)).also { ring = it }
            for (line in queue) runCatching { file.append(line) }
        }
        Diag.install { line -> queue.trySend(line) }
        Diag.trace("diag installed build=${BuildConfig.BUILD_TYPE}")
    }

    fun export(context: Context) {
        if (!BuildConfig.DIAGNOSTIC_LOGS) return
        val file = ring ?: return
        scope.launch {
            val uri = runCatching {
                val resolver = context.contentResolver
                val tmp = file.export(File(File(context.cacheDir, DIR), EXPORT))
                resolver.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI, MediaStore.MediaColumns.DISPLAY_NAME + " = ?", arrayOf(EXPORT))
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, EXPORT)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
                resolver.openOutputStream(uri)?.use { out -> tmp.inputStream().use { it.copyTo(out) } }
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                tmp.delete()
                uri
            }.getOrNull() ?: return@launch
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            withContext(Dispatchers.Main) {
                runCatching { context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            }
        }
    }

    const val CARD_TAG = "settings_diag_card"

    @Composable
    fun ExportCard() {
        if (!BuildConfig.DIAGNOSTIC_LOGS) return
        val context = LocalContext.current
        Gap(16.dp)
        Card(tag = CARD_TAG) {
            NavRow(AppText(R.string.diag_export_logs), onClick = { export(context) }, chevron = false, leading = { RowTile(Icons.Info) })
        }
    }
}
