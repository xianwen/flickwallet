package app.flickwallet.data.format

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object CheckedLabel {
    private val MINUTES = DateTimeFormatter.ofPattern("HH:mm")
    private val DAY = DateTimeFormatter.ofPattern("d MMM, HH:mm")
    private val DAY_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")

    fun text(checkedMs: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), words: FormatWords = FormatWords.EN): String {
        val t = LocalDateTime.ofInstant(Instant.ofEpochMilli(checkedMs), zone)
        val today = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone).toLocalDate()
        return when (t.toLocalDate()) {
            today -> t.format(MINUTES)
            today.minusDays(1) -> FormatWords.fill(words.yesterdayAt, t.format(MINUTES))
            else -> if (t.year == today.year) t.format(DAY) else t.format(DAY_YEAR)
        }
    }
}
