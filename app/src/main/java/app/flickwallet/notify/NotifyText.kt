package app.flickwallet.notify

import java.time.ZoneId
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.format.Money
import app.flickwallet.data.notify.Incoming

object NotifyText {
    fun title(i: Incoming): String = "Received " + amount(i)

    fun body(i: Incoming, walletName: String, nowMs: Long, zone: ZoneId): String {
        val at = i.knownAt ?: return walletLabel(walletName)
        return walletLabel(walletName) + if (nowMs - at > LATE_MS) ", " + whenText(at, nowMs, zone) else ""
    }

    fun summaryTitle(count: Int): String = "$count received"

    fun line(i: Incoming): String = amount(i)

    private fun amount(i: Incoming): String = Money.plain(Money.amountWithUnit(i.amount, i.asset))

    const val LATE_MS = 60 * 60_000L

    const val PUBLIC_TITLE = "New transaction"

    fun walletLabel(name: String): String = name

    fun whenText(ms: Long, nowMs: Long, zone: ZoneId): String {
        val clock = HomeFormat.clock(ms, zone)
        return when (val day = HomeFormat.group(ms, nowMs, zone)) {
            "Today" -> clock
            "Yesterday" -> "yesterday $clock"
            else -> "$day, $clock"
        }
    }
}
