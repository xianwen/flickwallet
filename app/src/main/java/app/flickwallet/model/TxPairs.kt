package app.flickwallet.model

import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxRow

object TxPairs {
    private fun key(t: TxRow): String? = t.hash.takeIf { it.startsWith("0x") }?.let { "${t.asset.chain}:${it.lowercase()}" }

    fun partners(rows: List<TxRow>): Map<Long, TxRow> {
        val out = HashMap<Long, TxRow>()
        for (same in rows.groupBy { key(it) }.filterKeys { it != null }.values) {
            if (same.size != 2 || same[0].asset == same[1].asset) continue
            out[same[0].id] = same[1]
            out[same[1].id] = same[0]
        }
        return out
    }

    fun partner(t: TxRow, rows: List<TxRow>): TxRow? = partners(rows)[t.id]

    fun leads(a: TxRow, b: TxRow, page: AssetId?): Boolean {
        val ca = page == null || AssetPages.covers(page, a.asset)
        val cb = page == null || AssetPages.covers(page, b.asset)
        if (ca != cb) return ca
        val oa = a.direction == Direction.OUT
        val ob = b.direction == Direction.OUT
        if (oa != ob) return oa
        return true
    }

    fun merge(rows: List<Pair<TxRow, RowUi>>, page: AssetId?): List<Pair<TxRow, RowUi>> {
        val pairs = partners(rows.map { it.first })
        if (pairs.isEmpty()) return rows
        val byId = rows.associateBy { it.first.id }
        val drop = HashSet<Long>()
        val second = HashMap<Long, RowUi>()
        for ((t, _) in rows) {
            if (t.id in drop || t.id in second) continue
            val p = pairs[t.id]?.takeIf { it.id in byId } ?: continue
            val (lead, other) = if (leads(t, p, page)) t to p else p to t
            drop += other.id
            second[lead.id] = byId.getValue(other.id).second
        }
        if (drop.isEmpty()) return rows
        return rows.filter { it.first.id !in drop }.map { (t, r) -> second[t.id]?.let { t to r.copy(second = it) } ?: (t to r) }
    }

    fun leadWith(rows: List<RowUi>, chosen: AssetId?): List<RowUi> {
        if (chosen == null || rows.none { it.second?.asset == chosen }) return rows
        return rows.map { r ->
            val s = r.second
            if (s == null || s.asset != chosen || r.asset == chosen) r
            else r.copy(symbol = s.symbol, amount = s.amount, received = s.received, struck = s.struck, usd = s.usd, asset = s.asset, searchAmount = s.searchAmount, second = r.copy(second = null))
        }
    }
}
