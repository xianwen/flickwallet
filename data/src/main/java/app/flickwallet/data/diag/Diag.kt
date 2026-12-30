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
        val text = Redact.line(message.replace('\n', ' ')).let { if (it.length > MAX_LINE) it.take(MAX_LINE) else it }
        s.write(stamp() + " [" + Thread.currentThread().name + "] " + text)
    }

    private fun stamp(): String = Instant.ofEpochMilli(clock()).toString()

    fun crashText(thread: String, e: Throwable): String {
        val trace = Redact.line(e.stackTraceToString())
        val text = stamp() + " crash thread=" + Redact.line(thread) + "\n" + trace
        return if (text.length > CRASH_MAX) text.take(CRASH_MAX) + "\ncut=" + CRASH_MAX else text
    }

    fun crashHandler(previous: Thread.UncaughtExceptionHandler?, write: (String) -> Unit) = Thread.UncaughtExceptionHandler { t, e ->
        runCatching { write(crashText(t.name, e)) }
        previous?.uncaughtException(t, e)
    }

    fun short(v: String?): String = when {
        v == null -> "-"
        v.length <= SHORT_KEEP -> v
        else -> v.take(6) + ".." + v.takeLast(4)
    }

    fun blockTime(t: Long?): String = if (t == null) "block_time=none (no block time yet)" else "block_time=" + Instant.ofEpochMilli(t)

    const val MAX_LINE = 400

    const val CRASH_MAX = 32_000

    private const val SHORT_KEEP = 12
}

object Redact {
    const val MARK = "[redacted]"

    private const val NAMES =
        "pin|pass|pwd|seed|mnemonic|phrase|words|secret|priv|key|token|auth|xpub|xprv|ypub|yprv|zpub|zprv|tpub|tprv|" +
            "derivation|path|balance|amount|value|fee|wei|sats|lamports"

    private val rules = listOf(
        Regex("""(?i)((?<![a-z0-9])[a-z0-9_]*(?:$NAMES)[a-z0-9_]*"?\s*[=:]\s*)("[^"]*"|'[^']*'|\[[^\]]*]|[^\s,;)}\]]+)""") to "$1$MARK",
        Regex("""(?<![\w/])m(?:/\d+['hH]?)+""") to MARK,
        Regex("""(?<![\w/])\d+['hH](?:/\d+['hH]?)+""") to MARK,
        Regex("""(?i)(?<![a-z])(?:[a-z]{3,8}\s+){5,}[a-z]{3,8}(?![a-z])""") to MARK,
    )
    private val long = Regex("""[A-Za-z0-9]{25,}""")
    private val name = Regex("""(?:[A-Z]{1,4}|[a-z])[a-z]*(?:[A-Z][a-z]+)+""")
    private val after = listOf(
        Regex("""(?i)(?<![0-9a-z])(?:0x)?[0-9a-f]{16,}(?![0-9a-z])""") to MARK,
        Regex("""\d{12,}""") to MARK,
        Regex("""(?i)(?<![\w.])\d[\d,_]*(?:\.\d+)?\s*(?:eth|btc|sol|trx|usdc|usdt|sats?|wei|gwei|lamports|sun)(?![a-z])""") to MARK,
        Regex("""(?<![\w.:])\d+\.\d+(?![\w.])""") to MARK,
    )

    fun line(s: String): String {
        var out = s
        for ((r, to) in rules) out = r.replace(out, to)
        out = long.replace(out) { m -> if (name.matches(m.value)) m.value else MARK }
        for ((r, to) in after) out = r.replace(out, to)
        return out
    }
}

class DiagFile(private val dir: File, private val maxBytes: Long = 512L * 1024) {
    private var bytes = -1L

    @Synchronized
    fun append(line: String) {
        val cur = File(dir, CURRENT)
        if (bytes < 0) {
            dir.mkdirs()
            bytes = if (cur.isFile) cur.length() else 0L
        }
        val data = (line + "\n").toByteArray(Charsets.UTF_8)
        if (bytes > 0 && bytes + data.size > maxBytes) {
            val prev = File(dir, PREVIOUS)
            prev.delete()
            cur.renameTo(prev)
            bytes = 0L
        }
        cur.appendBytes(data)
        bytes += data.size
    }

    @Synchronized
    fun writeCrash(text: String) {
        dir.mkdirs()
        File(dir, CRASH).writeText(text + "\n", Charsets.UTF_8)
    }

    @Synchronized
    fun export(out: File): File {
        out.parentFile?.mkdirs()
        out.outputStream().use { o ->
            for (name in listOf(PREVIOUS, CURRENT)) {
                val f = File(dir, name)
                if (f.isFile) f.inputStream().use { it.copyTo(o) }
            }
            val crash = File(dir, CRASH)
            if (crash.isFile) {
                o.write(("--- $CRASH ---\n").toByteArray(Charsets.UTF_8))
                crash.inputStream().use { it.copyTo(o) }
            }
        }
        return out
    }

    companion object {
        const val CURRENT = "notify.log"
        const val PREVIOUS = "notify.1.log"
        const val CRASH = "crash.txt"
    }
}
