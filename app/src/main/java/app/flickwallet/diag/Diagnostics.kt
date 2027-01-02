package app.flickwallet.diag

import android.annotation.SuppressLint
import android.content.Context
import android.os.StrictMode
import app.flickwallet.BuildConfig
import app.flickwallet.data.diag.Diag
import app.flickwallet.data.diag.DiagFile
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@SuppressLint("StaticFieldLeak")
object Diagnostics {
    private const val DIR = "diag"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var ring: DiagFile? = null
    @Volatile private var app: Context? = null
    private var crashHooked = false

    fun install(context: Context) {
        val app = context.applicationContext.also { this.app = it }
        val queue = Channel<String>(capacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        scope.launch {
            val file = DiagFile(File(app.filesDir, DIR)).also { ring = it }
            for (line in queue) runCatching { file.append(line) }
        }
        Diag.install { line -> queue.trySend(line) }
        hookCrashes()
        Diag.trace("diag installed build=${BuildConfig.BUILD_TYPE} code=${BuildConfig.VERSION_CODE}")
    }

    @Synchronized
    private fun hookCrashes() {
        if (crashHooked) return
        crashHooked = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(
            Diag.crashHandler(previous) { text ->
                val policy = StrictMode.allowThreadDiskWrites()
                try {
                    app?.let { DiagFile(File(it.filesDir, DIR)) }?.writeCrash(text)
                } finally {
                    StrictMode.setThreadPolicy(policy)
                }
            },
        )
    }

    suspend fun snapshot(context: Context): String = withContext(Dispatchers.IO) {
        (ring ?: DiagFile(File(context.applicationContext.filesDir, DIR))).snapshot()
    }
}
