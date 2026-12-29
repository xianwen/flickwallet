package app.flickwallet.data.diag

import java.io.File
import java.time.Instant

object Diag {
    fun interface Sink {
        fun write(line: String)
    }

    @Volatile
    private var sink: Sink? = null

    @Volatile
    var clock: () -> Long = ::wallNow

    private fun wallNow(): Long = app.flickwallet.data.rpc.Clock.System.nowMs()

    fun install(s: Sink?) {
        sink = s
    }

    val on: Boolean get() = sink != null

    fun trace(message: String) {
        val s = sink ?: return
        val text = if (message.length > MAX_LINE) message.take(MAX_LINE) else message
        s.write(Instant.ofEpochMilli(clock()).toString() + " [" + Thread.currentThread().name + "] " + text.replace('\n', ' '))
    }

    fun short(v: String?): String = when {
        v == null -> "-"
        v.length <= SHORT_KEEP -> v
        else -> v.take(6) + ".." + v.takeLast(4)
    }

    fun blockTime(t: Long?): String = if (t == null) "block_time=none (no block time yet)" else "block_time=" + Instant.ofEpochMilli(t)

    const val MAX_LINE = 400

    private const val SHORT_KEEP = 12
}

class DiagFile(private val dir: File, private val maxLines: Int = 1_000, private val maxBytes: Long = 500_000) {
    private var lines = -1
    private var bytes = 0L

    @Synchronized
    fun append(line: String) {
        val cur = File(dir, CURRENT)
        if (lines < 0) {
            dir.mkdirs()
            lines = if (cur.isFile) cur.useLines { s -> s.count() } else 0
            bytes = if (cur.isFile) cur.length() else 0L
        }
        if (lines >= maxLines || bytes >= maxBytes) {
            val prev = File(dir, PREVIOUS)
            prev.delete()
            cur.renameTo(prev)
            lines = 0
            bytes = 0L
        }
        val data = (line + "\n").toByteArray(Charsets.UTF_8)
        cur.appendBytes(data)
        lines++
        bytes += data.size
    }

    @Synchronized
    fun export(out: File): File {
        out.parentFile?.mkdirs()
        out.outputStream().use { o ->
            for (name in listOf(PREVIOUS, CURRENT)) {
                val f = File(dir, name)
                if (f.isFile) f.inputStream().use { it.copyTo(o) }
            }
        }
        return out
    }

    companion object {
        const val CURRENT = "notify.log"
        const val PREVIOUS = "notify.1.log"
    }
}
