package app.flickwallet.model


import app.flickwallet.R
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.store.TxRow
import app.flickwallet.ui.shortAddress
object TxDetailText {
    val SHOW_ADDRESS: String get() = AppText(R.string.detail_show_address)
    val HIDE_ADDRESS: String get() = AppText(R.string.detail_hide_address)
    val SHOW_TX: String get() = AppText(R.string.detail_show_tx)
    val HIDE_TX: String get() = AppText(R.string.detail_hide_tx)
    val COLLAPSED: String get() = AppText(R.string.state_collapsed)
    val EXPANDED: String get() = AppText(R.string.state_expanded)
    val COPY_ADDRESS: String get() = AppText(R.string.detail_copy_address)
    val COPY_TX: String get() = AppText(R.string.detail_copy_tx)
    val TX_LABEL: String get() = AppText(R.string.detail_tx_label)

    const val MAX_COLUMNS = 4

    fun short(v: String): String = shortAddress(v)

    fun shortDrawn(v: String): String = short(v).replace("…", "…\u200B")

    fun groups(v: String): List<String> = v.chunked(4)

    fun columns(available: Int, group: Int, gap: Int): Int =
        ((available + gap) / (group + gap).coerceAtLeast(1)).coerceIn(1, MAX_COLUMNS)

    fun spell(s: String): String = s.toCharArray().joinToString(" ")

    fun spokenShort(v: String): String = short(v).let { s ->
        if (s == v) spell(v) else AppText(R.string.detail_short_spoken, spell(s.substringBefore('…')), spell(s.substringAfter('…')))
    }

    fun spokenFull(v: String): String = groups(v).joinToString(", ") { spell(it) }

    fun recipient(label: String, ownName: String?, address: String, expanded: Boolean): String =
        "$label, " + (if (ownName != null) AppText(R.string.detail_your_wallet, ownName) + ", " else "") +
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
