package app.flickwallet.model

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.saveable.Saver
import java.time.Instant
import java.time.ZoneId
import app.flickwallet.core.ChainKind
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.AssetSort

import app.flickwallet.data.btc.BtcLedger
enum class TimeRange(val days: Int?, val sheet: String, val chip: String) {
    ALL(null, "All time", "All time"),
    D7(7, "Last 7 days", "7 days"),
    D30(30, "Last 30 days", "30 days"),
    D90(90, "Last 90 days", "90 days"),
    M12(365, "Last 12 months", "12 months"),
}

@Immutable
data class ActivityFilter(
    val asset: AssetId? = null,
    val time: TimeRange = TimeRange.ALL,
    val query: String = "",
    val searching: Boolean = false,
) {
    val chipsActive: Boolean get() = asset != null || time != TimeRange.ALL

    companion object {
        fun saver(walletId: Long?): Saver<ActivityFilter, Any> = Saver(
            save = { listOf(walletId ?: -1L, it.asset?.name ?: "", it.time.name, it.query, it.searching) },
            restore = { v ->
                val l = v as List<*>
                if (l.size != 5 || l[0] != (walletId ?: -1L)) {
                    ActivityFilter()
                } else {
                    ActivityFilter(
                        asset = (l[1] as String).takeIf { it.isNotEmpty() }?.let(AssetId::stored),
                        time = TimeRange.entries.firstOrNull { it.name == l[2] } ?: TimeRange.ALL,
                        query = l[3] as String,
                        searching = l[4] as Boolean,
                    )
                }
            },
        )
    }
}

object ActivityFilters {
    fun normalize(query: String): String {
        var s = query.filterNot { it.isWhitespace() || it == ' ' }
        URI_SCHEMES.firstOrNull { s.startsWith(it, ignoreCase = true) }?.let { scheme ->
            s = s.substring(scheme.length).substringBefore('?').substringBefore('@').substringBefore('/')
        }
        return (if (s.startsWith("0x") || s.startsWith("0X")) s.drop(2) else s).lowercase()
    }

    private val URI_SCHEMES = listOf("bitcoin:", "ethereum:", "tron:")

    fun cutoff(time: TimeRange, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val days = time.days ?: return null
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return today.minusDays((days - 1).toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
    }

    fun apply(rows: List<RowUi>, filter: ActivityFilter, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<RowUi> {
        if (filter.searching) {
            val q = normalize(filter.query)
            if (q.isEmpty()) return rows
            val amountQ = q.replace(",", "")
            return rows.filter { matches(it, q, amountQ) }
        }
        if (!filter.chipsActive) return rows
        val from = cutoff(filter.time, now, zone)
        return rows.filter { r ->
            (filter.asset == null || r.asset == filter.asset) && (from == null || r.group == RowUi.PENDING || r.atMs == null || r.atMs >= from)
        }
    }

    fun matches(row: RowUi, q: String, amountQ: String = q.replace(",", "")): Boolean {
        if (q.isEmpty()) return true
        if (row.hash.isNotEmpty() && flat(row.hash).contains(q)) return true
        if (row.counterparty != null) {
            val marker = row.counterparty.startsWith(BtcLedger.MANY_INPUTS) ||
                row.counterparty == BtcLedger.DATA_OUTPUT
            val text = if (marker) row.who else row.counterparty
            if (flat(text).contains(q)) return true
        }
        if (row.ownName != null && flat(row.ownName).contains(q)) return true
        row.asset?.let { a ->
            if (flat(a.symbol).contains(q) || flat(HomeFormat.name(a)).contains(q) || flat(network(a)).contains(q)) return true
        }
        return amountQ.isNotEmpty() && flat(row.amount).replace(",", "").contains(amountQ)
    }

    const val HIDDEN_MIN = 6

    fun matchesHidden(row: RowUi, q: String): Boolean {
        if (q.length < HIDDEN_MIN) return false
        if (row.hash.isNotEmpty() && flat(row.hash).contains(q)) return true
        return row.counterparty != null && flat(row.counterparty).contains(q)
    }

    fun highlightsAddress(counterparty: String?, query: String): Boolean {
        if (counterparty == null) return false
        val q = normalize(query)
        if (q.isEmpty()) return false
        val c = normalize(counterparty)
        return c == q || (q.length >= 6 && (c.startsWith(q) || c.endsWith(q)))
    }

    fun assetsIn(rows: List<RowUi>): List<AssetId> {
        val present = rows.mapNotNullTo(HashSet()) { it.asset }
        return AssetSort.FIXED.filter { it in present }
    }

    fun network(a: AssetId): String = when (a.chain) {
        ChainKind.ETH -> "Ethereum"
        ChainKind.BTC -> "Bitcoin"
        ChainKind.SOLANA -> "Solana"
        ChainKind.TRON -> "Tron"
    }

    fun label(a: AssetId): String = HomeFormat.network(a)?.let { "${HomeFormat.name(a)} $it" } ?: HomeFormat.name(a)

    private fun flat(s: String): String = s.filterNot { it.isWhitespace() || it == ' ' }.lowercase()
}
