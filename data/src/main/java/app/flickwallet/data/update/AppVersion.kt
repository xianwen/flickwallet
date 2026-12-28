package app.flickwallet.data.update

class AppVersion private constructor(
    private val parts: List<Long>,
    val name: String,
) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int {
        for (i in 0 until PARTS) {
            val c = parts[i].compareTo(other.parts[i])
            if (c != 0) return c
        }
        return 0
    }

    override fun equals(other: Any?) = other is AppVersion && compareTo(other) == 0
    override fun hashCode() = parts.hashCode()
    override fun toString() = name

    companion object {
        private const val PARTS = 4
        private const val MAX_DIGITS = 9

        fun parse(s: String): AppVersion? {
            var t = s.trim()
            if (t.startsWith('v') || t.startsWith('V')) t = t.substring(1)
            val cut = t.indexOfFirst { it == '-' || it == '+' }
            if (cut >= 0) t = t.substring(0, cut)
            val raw = t.split('.')
            if (raw.size !in 3..PARTS) return null
            if (raw.any { p -> p.isEmpty() || p.length > MAX_DIGITS || p.any { it !in '0'..'9' } }) return null
            return AppVersion(raw.map { it.toLong() } + List(PARTS - raw.size) { 0L }, t)
        }
    }
}

object UpdateRules {
    const val DAY_MS = 86_400_000L

    const val RETRY_MS = 3_600_000L

    fun autoDue(now: Long, checkedAt: Long?, triedAt: Long?): Boolean =
        elapsed(now, checkedAt, DAY_MS) && elapsed(now, triedAt, RETRY_MS)

    private fun elapsed(now: Long, at: Long?, span: Long) = at == null || at > now || now - at >= span

    fun available(latest: String?, current: String): String? {
        val l = latest?.let(AppVersion::parse) ?: return null
        val c = AppVersion.parse(current) ?: return null
        return l.name.takeIf { l > c }
    }

    fun banner(latest: String?, current: String, dismissed: String?): String? {
        val v = available(latest, current) ?: return null
        val d = dismissed?.let(AppVersion::parse) ?: return v
        return v.takeIf { AppVersion.parse(it)!! > d }
    }
}
