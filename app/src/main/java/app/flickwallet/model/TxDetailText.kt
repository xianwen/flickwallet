package app.flickwallet.model


import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.store.TxRow
import app.flickwallet.ui.shortAddress
object TxDetailText {
    const val SHOW_ADDRESS = "Show full address"
    const val HIDE_ADDRESS = "Hide full address"
    const val SHOW_TX = "Show full transaction ID"
    const val HIDE_TX = "Hide full transaction ID"
    const val COLLAPSED = "Collapsed"
    const val EXPANDED = "Expanded"
    const val COPY_ADDRESS = "Copy full address"
    const val COPY_TX = "Copy transaction ID"
    const val TX_LABEL = "Transaction ID"

    const val MAX_COLUMNS = 4

    fun short(v: String): String = shortAddress(v)

    fun shortDrawn(v: String): String = short(v).replace("…", "…\u200B")

    fun groups(v: String): List<String> = v.chunked(4)

    fun columns(available: Int, group: Int, gap: Int): Int =
        ((available + gap) / (group + gap).coerceAtLeast(1)).coerceIn(1, MAX_COLUMNS)

    fun spell(s: String): String = s.toCharArray().joinToString(" ")

    fun spokenShort(v: String): String = short(v).let { s ->
        if (s == v) spell(v) else "${spell(s.substringBefore('…'))}, ending ${spell(s.substringAfter('…'))}"
    }

    fun spokenFull(v: String): String = groups(v).joinToString(", ") { spell(it) }

    fun recipient(label: String, ownName: String?, address: String, expanded: Boolean): String =
        "$label, " + (if (ownName != null) "your wallet, $ownName, " else "") +
            (if (expanded) spokenFull(address) else spokenShort(address))

    fun txValue(hash: String, expanded: Boolean): String = if (expanded) spokenFull(hash) else spokenShort(hash)

    fun state(expanded: Boolean): String = if (expanded) EXPANDED else COLLAPSED

    fun addressAction(expanded: Boolean): String = if (expanded) HIDE_ADDRESS else SHOW_ADDRESS

    fun txAction(expanded: Boolean): String = if (expanded) HIDE_TX else SHOW_TX

    fun date(
        t: TxRow, firstSignedMs: Long? = null,
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    ): String? = t.shownAt(firstSignedMs)?.let { HomeFormat.dateTime(it, zone) }
}
