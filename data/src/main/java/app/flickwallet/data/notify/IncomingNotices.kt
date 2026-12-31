package app.flickwallet.data.notify

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.math.BigInteger
import app.flickwallet.core.ChainKind
import app.flickwallet.data.store.Wallets
import app.flickwallet.data.diag.Diag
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
    val out: Boolean = false,
    val status: TxStatus = TxStatus.CONFIRMED,
    val block: Long? = null,
) {
    val pending: Boolean get() = status == TxStatus.PENDING

    val key: String get() = keyOf(asset.name, hash, if (out) Direction.OUT.name else Direction.IN.name)

    companion object {
        fun keyOf(asset: String, hash: String, direction: String) = "$asset:$hash:$direction"
    }
}

data class Gone(val walletId: Long, val key: String)

data class Settled(
    val confirmed: List<Incoming> = emptyList(),
    val gone: List<Gone> = emptyList(),
    val progress: List<Incoming> = emptyList(),
)

class IncomingNotices(
    private val store: Store,
    private val outgoing: OutgoingNotice = OutgoingNotice.CURRENT,
    private val visibleProgress: () -> Set<Long> = { emptySet() },
    private val clock: () -> Long,
) {
    suspend fun take(silent: (walletId: Long) -> Boolean, onQuiet: (Incoming) -> Unit = {}): List<Incoming> {
        val muted = ArrayList<Incoming>()
        val visible = store.write(setOf(Table.NOTIFY)) { db -> select(db, silent, muted) }
        muted.forEach(onQuiet)
        return visible
    }

    private fun select(db: SQLiteDatabase, silent: (Long) -> Boolean, muted: MutableList<Incoming>): List<Incoming> {
        val now = clock()
        val fresh = if (Diag.on) runCatching { traceNewRows(db) }.getOrDefault(emptyList()) else emptyList()
        val decided = HashSet<Long>()
        val wallets = db.rawQuery("SELECT id FROM wallets WHERE address IS NOT NULL", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0)) }
        }
        val hidden = db.rawQuery("SELECT id FROM wallets WHERE hidden = 1", null).use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }
        val own by lazy { ownAddressMap(db) }
        val out = ArrayList<Incoming>()
        val prices = WalletRepository.usdPrices(db)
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
                val realEth = cand.asset == AssetId.ETH && !placeholder && !cand.out
                val below = if (placeholder && cand.block != null) placeholderBelow(db, id, cand.block) else null
                val byReal = placeholder && cand.block != null && (
                    (realEthTop != null && realEthTop <= cand.block && (below == null || realEthTop > below)) ||
                        realRecorded(db, id, below, cand.block, cand.createdAt)
                    )
                val covered = if (placeholder) byReal
                else realEth && cand.block != null && placeholderTop != null && cand.block <= placeholderTop
                val hiddenBy = if (!SpamRules.isCandidate(cand.row, prices)) null else SpamRules.reason(
                    cand.row, refs.getOrPut(cand.address to cand.asset.chain) { WalletRepository.spamRefs(db, id, cand.address, cand.asset.chain) }, prices,
                )
                val spam = hiddenBy?.spam == true
                val underCent = hiddenBy == SpamRules.Hidden.UNDER_CENT
                val sendNotPosted = cand.out && !outgoing.posts(cand.origin, ownTransfer(db, id, cand, own))
                val reason = NoticeReason.of(isHidden, quiet, sendNotPosted, spam, cand.amount.signum() <= 0, covered, underCent)
                val mute = reason != NoticeReason.POST
                if (Diag.on) {
                    decided += cand.incoming.rowId
                    Diag.trace("decide wallet=$id asset=${cand.asset} dir=${if (cand.out) Direction.OUT else Direction.IN} tx=${Diag.short(cand.hash)}:${cand.incoming.logIndex} block=${cand.block} ${Diag.blockTime(cand.incoming.knownAt)} result=${reason.text}")
                }
                db.insertOrThrow("notified", null, ContentValues().apply {
                    put("wallet_id", id); put("key", cand.incoming.key); put("at", now); if (!byReal) cand.block?.let { put("block", it) }
                    put("pending", if (!mute && cand.incoming.pending) 1 else 0)
                })
                if (placeholder && cand.block != null && !byReal) placeholderTop = maxOf(placeholderTop ?: cand.block, cand.block)
                if (realEth && cand.block != null && !mute) realEthTop = maxOf(realEthTop ?: cand.block, cand.block)
                if (!mute) out += cand.incoming
                else if (quiet && !isHidden && !spam && !underCent && !cand.out && cand.amount.signum() > 0 && !covered) muted += cand.incoming
            }
        }
        if (Diag.on) runCatching { traceWaiting(db, fresh, decided) }
        return java.util.Collections.unmodifiableList(out)
    }

    @Volatile private var traceSeenId = -1L
    private val traceSince = clock() - 60_000

    private class NewRow(val id: Long, val walletId: Long, val key: String, val status: TxStatus?, val staged: Boolean, val tx: String)

    private fun traceNewRows(db: SQLiteDatabase): List<NewRow> {
        val rows = ArrayList<NewRow>()
        db.rawQuery(
            "SELECT id, wallet_id, asset, direction, status, block, block_time, staged_below, hash, log_index FROM tx " +
                "WHERE id > ? AND created_at >= ? ORDER BY id LIMIT 200",
            arrayOf(traceSeenId.toString(), traceSince.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                val tx = Diag.short(c.getString(8)) + ":" + c.getLong(9)
                val block = if (c.isNull(5)) null else c.getLong(5)
                val time = if (c.isNull(6)) null else c.getLong(6)
                Diag.trace("row new wallet=${c.getLong(1)} asset=${c.getString(2)} dir=${c.getString(3)} status=${c.getString(4)} block=$block ${Diag.blockTime(time)} tx=$tx")
                rows += NewRow(
                    c.getLong(0), c.getLong(1), Incoming.keyOf(c.getString(2), c.getString(8), c.getString(3)),
                    storedEnum<TxStatus>(c.getString(4)), !c.isNull(7), tx,
                )
                traceSeenId = maxOf(traceSeenId, c.getLong(0))
            }
        }
        return rows
    }

    private fun traceWaiting(db: SQLiteDatabase, fresh: List<NewRow>, decided: Set<Long>) {
        for (r in fresh) {
            if (r.id in decided) continue
            val told = db.rawQuery("SELECT 1 FROM notified WHERE wallet_id = ? AND key = ? LIMIT 1", arrayOf(r.walletId.toString(), r.key)).use { it.moveToFirst() }
            Diag.trace("decide wallet=${r.walletId} tx=${r.tx} result=${NoticeReason.waiting(r.status, r.staged, told).text}")
        }
    }

    suspend fun settle(): Settled {
        val visible = visibleProgress()
        return store.write(setOf(Table.NOTIFY)) { db -> settleWatched(db, visible) }
    }

    private fun settleWatched(db: SQLiteDatabase, visible: Set<Long>): Settled {
        val watched = db.rawQuery("SELECT wallet_id, key FROM notified WHERE pending = 1", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0) to c.getString(1)) }
        }
        val confirmed = ArrayList<Incoming>()
        val progress = ArrayList<Incoming>()
        if (visible.isNotEmpty()) {
            val args = visible.map { it.toString() }.toTypedArray()
            db.rawQuery("$SELECT_ROW, wallet_id FROM tx WHERE id IN (${visible.joinToString { "?" }})", args).use { c ->
                while (c.moveToNext()) incomingOf(c.getLong(12), c)?.let(progress::add)
            }
        }
        val gone = ArrayList<Gone>()
        for ((id, key) in watched) {
            val rows = rowsOf(db, id, key)
            val mined = rows.firstOrNull { it.status in SUCCESS }
            val end = when {
                mined != null -> { confirmed += mined; "confirmed" }
                rows.any { it.status == TxStatus.FAILED } -> { gone += Gone(id, key); "failed" }
                rows.any { it.status in IN_FLIGHT_SET } -> continue
                else -> { gone += Gone(id, key); "gone" }
            }
            db.update("notified", ContentValues().apply { put("pending", 0) }, "wallet_id = ? AND key = ?", arrayOf(id.toString(), key))
            if (Diag.on) Diag.trace("settled wallet=$id tx=${Diag.short(key.substringAfter(':').substringBeforeLast(':'))} dir=${key.substringAfterLast(':')} end=$end")
        }
        return Settled(confirmed, gone, progress)
    }

    private fun rowsOf(db: SQLiteDatabase, id: Long, key: String): List<Incoming> {
        val asset = key.substringBefore(':')
        val direction = key.substringAfterLast(':')
        val hash = key.substringAfter(':').substringBeforeLast(':')
        return db.rawQuery(
            "$SELECT_ROW FROM tx WHERE wallet_id = ? AND asset = ? AND hash = ? AND direction = ? ORDER BY status IN ($MINED) DESC, id",
            arrayOf(id.toString(), asset, hash, direction),
        ).use { c -> buildList { while (c.moveToNext()) incomingOf(id, c)?.let(::add) } }
    }

    private fun incomingOf(id: Long, c: Cursor): Incoming? {
        val asset = AssetId.stored(c.getString(3)) ?: return null
        val at = if (c.isNull(7)) c.getLong(8) else c.getLong(7)
        return Incoming(
            id, c.getLong(0), c.getString(1), c.getLong(2), asset, c.getString(4).toBigIntegerOrNull() ?: BigInteger.ZERO, at,
            if (c.isNull(7)) null else c.getLong(7), out = c.getString(10) == Direction.OUT.name,
            status = storedEnum<TxStatus>(c.getString(11)) ?: TxStatus.CONFIRMED,
            block = if (c.isNull(6)) null else c.getLong(6),
        )
    }

    private fun ownAddressMap(db: SQLiteDatabase): Map<String, Long> {
        val own = HashMap<String, Long>()
        db.rawQuery("SELECT id, address FROM wallets WHERE address IS NOT NULL", null).use { c ->
            while (c.moveToNext()) own[c.getString(1).lowercase()] = c.getLong(0)
        }
        own.putAll(Wallets.btcOwners(db))
        db.rawQuery("SELECT DISTINCT t.wallet_id, t.address FROM tx t JOIN wallets w ON w.id = t.wallet_id AND w.address IS NOT NULL", null).use { c ->
            while (c.moveToNext()) own.putIfAbsent(c.getString(1).lowercase(), c.getLong(0))
        }
        db.rawQuery("SELECT w.id, k.address FROM account_key k JOIN wallets w ON w.group_id = k.group_id AND w.account_index = k.account_index", null).use { c ->
            while (c.moveToNext()) own.putIfAbsent(c.getString(1).lowercase(), c.getLong(0))
        }
        return own
    }

    private fun ownTransfer(db: SQLiteDatabase, id: Long, cand: Candidate, own: Map<String, Long>): Boolean {
        if (cand.from?.let { own[it.lowercase()] }?.let { it != id } == true) return true
        return db.rawQuery(
            "SELECT 1 FROM tx t JOIN wallets w ON w.id = t.wallet_id AND w.address IS NOT NULL " +
                "WHERE t.hash = ? AND t.asset = ? AND t.direction = 'IN' AND t.wallet_id <> ? LIMIT 1",
            arrayOf(cand.hash, cand.asset.name, id.toString()),
        ).use { it.moveToFirst() }
    }

    private fun placeholderBelow(db: SQLiteDatabase, id: Long, block: Long): Long? =
        db.rawQuery(
            "SELECT MAX(block) FROM tx WHERE wallet_id = ? AND asset = 'ETH' AND hash LIKE 'balance:%' AND block IS NOT NULL AND block < ?",
            arrayOf(id.toString(), block.toString()),
        ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }

    private fun realRecorded(db: SQLiteDatabase, id: Long, below: Long?, block: Long, createdAt: Long): Boolean =
        db.rawQuery(
            "SELECT 1 FROM notified n WHERE n.wallet_id = ? AND n.key LIKE 'ETH:%:IN' AND n.key NOT LIKE 'ETH:balance:%' " +
                "AND n.block IS NOT NULL AND n.block <= ? AND n.block > ? AND n.at >= ? LIMIT 1",
            arrayOf(id.toString(), block.toString(), (below ?: Long.MIN_VALUE).toString(), createdAt.toString()),
        ).use { it.moveToFirst() }

    private class Candidate(
        val incoming: Incoming,
        val from: String?,
        val block: Long?,
        val createdAt: Long,
        val address: String,
        val origin: Origin,
    ) {
        val asset get() = incoming.asset
        val out get() = incoming.out
        val hash get() = incoming.hash
        val amount get() = incoming.amount

        val row: TxRow get() = TxRow(
            hash = hash, logIndex = incoming.logIndex, direction = if (out) Direction.OUT else Direction.IN, asset = asset,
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

    private fun candidates(db: SQLiteDatabase, id: Long, chains: List<ChainBase>): List<Candidate> {
        val args = arrayListOf(id.toString())
        val rules = chains.joinToString(" OR ", "(", ")") { b ->
            args += b.since.toString()
            val assets = AssetId.sqlList(b.chain)
            when (ChainRules.notice(b.chain)) {
                ChainRules.Notice.BLOCK -> {
                    args += (b.block ?: Long.MAX_VALUE).toString()
                    args += b.since.toString()
                    "(t.asset IN $assets AND ((t.block_time IS NOT NULL AND t.block_time >= ?) OR (t.block IS NOT NULL AND t.block > ?) OR " +
                        "(t.block_time IS NULL AND t.block IS NULL AND t.created_at >= ?)))"
                }
                ChainRules.Notice.SEEN -> {
                    args += b.since.toString()
                    "(t.asset IN $assets AND ((t.block_time IS NOT NULL AND t.block_time >= ?) OR t.created_at >= ?))"
                }
            }
        }
        val sql = """
            $SELECT_ROW, $LOCAL FROM (
                SELECT t.*, ROW_NUMBER() OVER (
                    PARTITION BY t.asset, t.hash, t.direction ORDER BY t.status IN ($MINED) DESC, t.id
                ) AS nth FROM tx t
                WHERE t.wallet_id = ? AND t.asset IN $KNOWN_ASSETS AND t.direction IN ('IN', 'OUT')
                  AND t.status IN ($DECIDED)
                  AND t.staged_below IS NULL
                  AND $rules
                  AND NOT EXISTS (SELECT 1 FROM notified n WHERE n.wallet_id = t.wallet_id AND n.key = $TX_KEY)
            ) x WHERE nth = 1
            ORDER BY COALESCE(block, 9223372036854775807), id
            LIMIT $MAX_PER_ROUND
        """
        return db.rawQuery(sql, args.toTypedArray()).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val incoming = incomingOf(id, c) ?: continue
                    val block = if (c.isNull(6)) null else c.getLong(6)
                    add(
                        Candidate(
                            incoming,
                            from = if (c.isNull(5)) null else c.getString(5),
                            block = block,
                            createdAt = c.getLong(8),
                            address = c.getString(9),
                            origin = if (c.getInt(12) == 1) Origin.LOCAL else Origin.EXTERNAL,
                        ),
                    )
                }
            }
        }
    }

    companion object {
        private const val TX_KEY = "t.asset || ':' || t.hash || ':' || t.direction"

        private const val SELECT_ROW = "SELECT id, hash, log_index, asset, amount, counterparty, block, block_time, created_at, address, direction, status"

        private const val DECIDED = "'PENDING', 'CONFIRMED', 'FINAL'"

        private const val LOCAL =
            "EXISTS (SELECT 1 FROM tx o WHERE o.wallet_id = x.wallet_id AND o.hash = x.hash AND o.direction = 'OUT' AND o.log_index = -1 AND o.raw IS NOT NULL)"

        private val SUCCESS = setOf(TxStatus.CONFIRMED, TxStatus.FINAL)

        private const val MINED = "'CONFIRMED', 'FINAL', 'FAILED'"

        private val IN_FLIGHT_SET = setOf(TxStatus.SIGNED, TxStatus.PENDING, TxStatus.UNSEEN)

        private val KNOWN_ASSETS = AssetId.sqlList()

        const val MAX_PER_ROUND = 50
    }
}
