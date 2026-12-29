package app.flickwallet.data.live

import java.time.ZoneId
import app.flickwallet.data.format.CheckedLabel
import app.flickwallet.data.format.FormatWords

object StatusTimes {
    const val STALE_MS = 2 * 60_000L

    fun stale(readMs: Long?, nowMs: Long): Boolean = readMs == null || nowMs - readMs > STALE_MS

    fun clock(ms: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), words: FormatWords = FormatWords.EN): String =
        CheckedLabel.text(ms, nowMs, zone, words)
}
