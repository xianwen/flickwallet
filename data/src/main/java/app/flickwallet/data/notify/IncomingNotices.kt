package app.flickwallet.data.notify

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.math.BigInteger
import app.flickwallet.core.ChainKind
import app.flickwallet.data.format.SpamRules
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.ChainRules
import app.flickwallet.data.store.NoticeBaselines
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.Table
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.WalletRepository
import app.flickwallet.data.store.storedEnum

import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxStatus
data class Incoming(
    val walletId: Long,
    val rowId: Long,
    val hash: String,
    val logIndex: Long,
    val asset: AssetId,
    val amount: BigInteger,
    val at: Long,
    val knownAt: Long? = at,
) {
    val key: String get() = keyOf(asset.name, hash, logIndex)

    companion object {
        fun keyOf(asset: String, hash: String, logIndex: Long) = "$asset:$hash:$logIndex"
    }
}

class IncomingNotices(private val store: Store, private val clock: () -> Long) {
    suspend fun take(silent: (walletId: Long) -> Boolean, onQuiet: (Incoming) -> Unit = {}): List<Incoming> {
        val muted = ArrayList<Incoming>()
        val visible = store.write(setOf(Table.NOTIFY)) { db -> select(db, silent, muted) }
        muted.forEach(onQuiet)
        return visible
    }

    private fun select(db: SQLiteDatabase, silent: (Long) -> Boolean, muted: MutableList<Incoming>): List<Incoming> {
        val now = clock()
        val wallets = db.rawQuery("SELECT id FROM wallets WHERE address IS NOT NULL", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0)) }
        }
        val hidden = db.rawQuery("SELECT id FROM wallets WHERE hidden = 1", null).use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }
        val own = ownAddresses(db)
        fun fromOwn(cand: Candidate): Boolean = cand.from?.let { ChainRules.norm(cand.asset.chain, it) in own[cand.asset.chain].orEmpty() } == true
        val out = ArrayList<Incoming>()
        for (id in wallets) {
            if (!hasBaseline(db, id)) {
                NoticeBaselines.open(db, id, now)
                for (c in ChainKind.entries) head(db, id, c)?.let { NoticeBaselines.noteHead(db, id, c, it, now) }
                continue
            }
            val chains = chainBaselines(db, id, now)
            if (chains.isEmpty()) continue
            val isHidden = id in hidden
            val quiet = isHidden || silent(id)
            var placeholderTop = db.rawQuery("SELECT MAX(block) FROM notified WHERE wallet_id = ? AND key LIKE 'ETH:balance:%'", arrayOf(id.toString()))
                .use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
            var realEthTop: Long? = null
            val refs = HashMap<Pair<String, ChainKind>, SpamRules.Refs>()
            for (cand in candidates(db, id, chains)) {
                val placeholder = cand.asset == AssetId.ETH && cand.hash.startsWith("balance:")
                val realEth = cand.asset == AssetId.ETH && !placeholder
                val below = if (placeholder && cand.block != null) placeholderBelow(db, id, cand.block) else null
                val byReal = placeholder && cand.block != null && (
                    (realEthTop != null && realEthTop <= cand.block && (below == null || realEthTop > below)) ||
                        realRecorded(db, id, below, cand.block, cand.createdAt)
                    )
                val covered = if (placeholder) byReal
                else realEth && cand.block != null && placeholderTop != null && cand.block <= placeholderTop
                val spam = SpamRules.isDust(cand.row) && SpamRules.reason(
                    cand.row, refs.getOrPut(cand.address to cand.asset.chain) { WalletRepository.spamRefs(db, id, cand.address, cand.asset.chain) },
                ) != null
                val mute = quiet || spam || cand.amount.signum() <= 0 || fromOwn(cand) || covered || ownSend(db, id, cand.hash)
                db.insertOrThrow("notified", null, ContentValues().apply {
                    put("wallet_id", id); put("key", cand.incoming.key); put("at", now); if (!byReal) cand.block?.let { put("block", it) }
                })
                if (placeholder && cand.block != null && !byReal) placeholderTop = maxOf(placeholderTop ?: cand.block, cand.block)
                if (realEth && cand.block != null && !mute) realEthTop = maxOf(realEthTop ?: cand.block, cand.block)
                if (!mute) out += cand.incoming
                else if (quiet && !isHidden && !spam && cand.amount.signum() > 0 && !fromOwn(cand) && !covered) muted += cand.incoming
            }
        }
        return java.util.Collections.unmodifiableList(out)
    }

    private fun ownSend(db: SQLiteDatabase, id: Long, hash: String): Boolean =
        db.rawQuery("SELECT 1 FROM tx WHERE hash = ? AND direction = 'OUT' AND wallet_id <> ? LIMIT 1", arrayOf(hash, id.toString())).use { it.moveToFirst() }

    private fun placeholderBelow(db: SQLiteDatabase, id: Long, block: Long): Long? =
        db.rawQuery(
            "SELECT MAX(block) FROM tx WHERE wallet_id = ? AND asset = 'ETH' AND hash LIKE 'balance:%' AND block IS NOT NULL AND block < ?",
            arrayOf(id.toString(), block.toString()),
        ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }

    private fun realRecorded(db: SQLiteDatabase, id: Long, below: Long?, block: Long, createdAt: Long): Boolean =
        db.rawQuery(
            "SELECT 1 FROM notified WHERE wallet_id = ? AND key LIKE 'ETH:%' AND key NOT LIKE 'ETH:balance:%' " +
                "AND block IS NOT NULL AND block <= ? AND block > ? AND at >= ? LIMIT 1",
            arrayOf(id.toString(), block.toString(), (below ?: Long.MIN_VALUE).toString(), createdAt.toString()),
        ).use { it.moveToFirst() }

    private class Candidate(val incoming: Incoming, val from: String?, val block: Long?, val createdAt: Long, val address: String) {
        val asset get() = incoming.asset
        val hash get() = incoming.hash
        val amount get() = incoming.amount

        val row: TxRow get() = TxRow(
            hash = hash, logIndex = incoming.logIndex, direction = Direction.IN, asset = asset,
            counterparty = from, amount = amount, status = TxStatus.CONFIRMED, createdAt = createdAt, updatedAt = createdAt,
        )
    }

    private fun hasBaseline(db: SQLiteDatabase, id: Long): Boolean =
        db.rawQuery("SELECT 1 FROM notify_baseline WHERE wallet_id = ?", arrayOf(id.toString())).use { it.moveToFirst() }

    private class ChainBase(val chain: ChainKind, val since: Long, val block: Long?)

    private fun chainBaselines(db: SQLiteDatabase, id: Long, now: Long): List<ChainBase> {
        val stored = db.rawQuery("SELECT chain, since_ms, block FROM notify_chain WHERE wallet_id = ?", arrayOf(id.toString())).use { c ->
            buildMap { while (c.moveToNext()) storedEnum<ChainKind>(c.getString(0))?.let { put(it, c.getLong(1) to (if (c.isNull(2)) null else c.getLong(2))) } }
        }
        return ChainKind.entries.mapNotNull { chain ->
            val s = stored[chain]
            if (s == null) {
                val head = head(db, id, chain)
                if (head != null || (ChainRules.notice(chain) == ChainRules.Notice.SEEN && hasBalance(db, id, chain))) {
                    NoticeBaselines.noteHead(db, id, chain, head, now)
                }
                return@mapNotNull null
            }
            val block = s.second ?: if (ChainRules.notice(chain) == ChainRules.Notice.BLOCK) {
                firstBlock(db, id, chain, s.first)?.also { NoticeBaselines.noteHead(db, id, chain, it, now) }
            } else {
                null
            }
            ChainBase(chain, s.first, block)
        }
    }

    private fun firstBlock(db: SQLiteDatabase, id: Long, chain: ChainKind, since: Long): Long? {
        val head = head(db, id, chain) ?: return null
        val firstNew = db.rawQuery(
            "SELECT MIN(block) FROM tx WHERE wallet_id = ? AND asset IN ${AssetId.sqlList(chain)} AND direction = 'IN' AND block IS NOT NULL AND block_time IS NULL AND created_at >= ?",
            arrayOf(id.toString(), since.toString()),
        ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
        return if (firstNew != null) minOf(head, firstNew - 1) else head
    }

    private fun head(db: SQLiteDatabase, id: Long, chain: ChainKind): Long? =
        db.rawQuery("SELECT MAX(block) FROM balance WHERE wallet_id = ? AND asset IN ${AssetId.sqlList(chain)}", arrayOf(id.toString()))
            .use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }

    private fun hasBalance(db: SQLiteDatabase, id: Long, chain: ChainKind): Boolean =
        db.rawQuery("SELECT 1 FROM balance WHERE wallet_id = ? AND asset IN ${AssetId.sqlList(chain)} LIMIT 1", arrayOf(id.toString())).use { it.moveToFirst() }

    private fun ownAddresses(db: SQLiteDatabase): Map<ChainKind, Set<String>> {
        val own = HashMap<ChainKind, HashSet<String>>()
        fun add(chain: ChainKind, address: String?) {
            if (!address.isNullOrEmpty()) own.getOrPut(chain) { HashSet() } += ChainRules.norm(chain, address)
        }
        db.rawQuery("SELECT address, btc_address FROM wallets", null).use { c ->
            while (c.moveToNext()) {
                add(ChainKind.ETH, if (c.isNull(0)) null else c.getString(0))
                add(ChainKind.BTC, if (c.isNull(1)) null else c.getString(1))
            }
        }
        db.rawQuery("SELECT chain, address FROM account_key", null).use { c ->
            while (c.moveToNext()) storedEnum<ChainKind>(c.getString(0))?.let { add(it, c.getString(1)) }
        }
        return own
    }

    private fun candidates(db: SQLiteDatabase, id: Long, chains: List<ChainBase>): List<Candidate> {
        val args = arrayListOf(id.toString())
        val rules = chains.joinToString(" OR ", "(", ")") { b ->
            args += b.since.toString()
            val assets = AssetId.sqlList(b.chain)
            when (ChainRules.notice(b.chain)) {
                ChainRules.Notice.BLOCK -> {
                    args += (b.block ?: Long.MAX_VALUE).toString()
                    "(t.asset IN $assets AND ((t.block_time IS NOT NULL AND t.block_time >= ?) OR (t.block IS NOT NULL AND t.block > ?)))"
                }
                ChainRules.Notice.SEEN -> {
                    args += b.since.toString()
                    "(t.asset IN $assets AND ((t.block_time IS NOT NULL AND t.block_time >= ?) OR t.created_at >= ?))"
                }
            }
        }
        val sql = """
            SELECT t.id, t.hash, t.log_index, t.asset, t.amount, t.counterparty, t.block, t.block_time, t.created_at, t.address FROM tx t
            WHERE t.wallet_id = ? AND t.asset IN $KNOWN_ASSETS AND t.direction = 'IN' AND t.status IN ('CONFIRMED', 'FINAL') AND t.staged_below IS NULL
              AND ${TxRow.SHOWN_SQL}
              AND $rules
              AND NOT EXISTS (SELECT 1 FROM notified n WHERE n.wallet_id = t.wallet_id AND n.key = t.asset || ':' || t.hash || ':' || t.log_index)
            ORDER BY COALESCE(t.block, 9223372036854775807), t.id
            LIMIT $MAX_PER_ROUND
        """
        return db.rawQuery(sql, args.toTypedArray()).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val asset = AssetId.stored(c.getString(3)) ?: continue
                    val block = if (c.isNull(6)) null else c.getLong(6)
                    val at = if (c.isNull(7)) c.getLong(8) else c.getLong(7)
                    add(
                        Candidate(
                            Incoming(id, c.getLong(0), c.getString(1), c.getLong(2), asset, c.getString(4).toBigIntegerOrNull() ?: BigInteger.ZERO, at, if (c.isNull(7)) null else c.getLong(7)),
                            from = if (c.isNull(5)) null else c.getString(5),
                            block = block,
                            createdAt = c.getLong(8),
                            address = c.getString(9),
                        ),
                    )
                }
            }
        }
    }

    companion object {
        private val KNOWN_ASSETS = AssetId.sqlList()

        const val MAX_PER_ROUND = 50
    }
}
