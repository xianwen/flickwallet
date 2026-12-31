package app.flickwallet.notify

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import app.flickwallet.R
import app.flickwallet.model.AppText
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.format.Money
import app.flickwallet.data.notify.Incoming

object NotifyText {
    fun title(i: Incoming): String = AppText(if (i.out) R.string.notify_sent else R.string.notify_received, amount(i))

    fun body(i: Incoming, walletName: String?, nowMs: Long, zone: ZoneId): String? {
        val late = i.knownAt?.takeIf { nowMs - it > LATE_MS }?.let { whenText(it, nowMs, zone) }
        return listOfNotNull(walletName?.let(::walletLabel), late).joinToString(", ").ifEmpty { null }
    }

    fun summaryTitle(count: Int, anyOut: Boolean = false): String {
        require(count >= 2) { "a summary is for two or more" }
        return AppText(if (anyOut) R.string.notify_count else R.string.notify_received_count, count)
    }

    fun line(i: Incoming): String = amount(i)

    private fun amount(i: Incoming): String = Money.plain(Money.amountWithUnit(i.amount, i.asset))

    const val LATE_MS = 60 * 60_000L

    val PUBLIC_TITLE: String get() = AppText(R.string.notify_public_title)

    val CHANNEL_NAME: String get() = AppText(R.string.notify_channel)

    val PENDING: String get() = AppText(R.string.notify_pending)

    fun confirmed(count: Int): String {
        require(count >= 1) { "a confirmation snackbar is for one or more" }
        return if (count == 1) AppText(R.string.notify_confirmed) else AppText(R.string.notify_confirmed_count, count)
    }

    fun walletLabel(name: String): String = name

    fun whenText(ms: Long, nowMs: Long, zone: ZoneId): String {
        val clock = HomeFormat.clock(ms, zone)
        val day = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone).toLocalDate()
        val today = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone).toLocalDate()
        return when (day) {
            today -> clock
            today.minusDays(1) -> AppText(R.string.notify_yesterday_at, clock)
            else -> HomeFormat.group(ms, nowMs, zone) + ", " + clock
        }
    }
}
