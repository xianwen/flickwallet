package app.flickwallet.data.store

import app.flickwallet.sync.history.BatchHistory
import app.flickwallet.data.rpc.Clock
import android.content.ContentValues
import app.flickwallet.sync.history.HistoryDelta
import app.flickwallet.data.chain.tron.TronSync
import app.flickwallet.data.protocol.TronProtocol
import app.flickwallet.data.sync.ReadOrder
import app.flickwallet.data.sync.BatchVerification.Projection
import app.flickwallet.data.sync.CommitTurn
import app.flickwallet.data.sync.Disposition
import app.flickwallet.data.assembly.SQLiteWriter
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.math.BigInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import app.flickwallet.data.chain.tron.TronProviders
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.format.SpamRules
import app.flickwallet.data.price.UsdPrices
import app.flickwallet.data.price.stable

import app.flickwallet.core.ChainKind
import app.flickwallet.data.chain.tron.TronSendAdapter
import app.flickwallet.data.format.VisibleRows
import app.flickwallet.data.history.HistoryBackfill
import app.flickwallet.data.history.HistoryFirstState
import app.flickwallet.data.history.HistoryStreams
import app.flickwallet.data.live.CheckedStore
import app.flickwallet.data.model.EndpointConfig
import app.flickwallet.data.model.EndpointKind
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.send.SendService
import app.flickwallet.data.send.TxMoves
import app.flickwallet.data.sync.LogScanner
import app.flickwallet.data.history.LogBackfill
class NonceHeldException : IllegalStateException("another send from this wallet is waiting at that nonce")

class WalletRepository(
    private val store: Store,
    val walletId: Long = 1,
    private val checkWalletExists: Boolean = false,
    private val tronAccount: String? = null,
    internal val tronIndex: Int? = null,
) {
    companion object {
        internal suspend fun commitTron(write: TronProviders.Balance, turn: CommitTurn) =
            BalanceCommit.run(write, turn)

        const val META_REJECTED_HORIZON = "rejected_settled_below"

        const val DUST_CAP = 2_000

        private const val ORDER = "ORDER BY COALESCE(block_time, created_at) DESC, id DESC"

        private val NEWEST_FIRST = compareByDescending<TxRow> { it.at }.thenByDescending { it.id }

        internal const val PLACEHOLDER_SHOWN_SQL =
            "NOT (tx.asset = 'ETH' AND tx.hash LIKE 'balance:%' AND tx.block IS NOT NULL AND EXISTS (" +
                "SELECT 1 FROM tx r WHERE r.wallet_id = tx.wallet_id AND r.address = tx.address AND r.asset = 'ETH' AND r.direction = 'IN' " +
                "AND r.hash NOT LIKE 'balance:%' AND r.block IS NOT NULL AND r.block <= tx.block AND r.block > COALESCE((" +
                "SELECT MAX(p.block) FROM tx p WHERE p.wallet_id = tx.wallet_id AND p.address = tx.address AND p.asset = 'ETH' AND p.hash LIKE 'balance:%' " +
                "AND p.block IS NOT NULL AND p.block < tx.block), -1)))"

        internal fun usdPrices(db: SQLiteDatabase): UsdPrices {
            val answers = app.flickwallet.data.price.PricePair.entries.mapNotNull { p ->
                val row = db.rawQuery("SELECT answer, decimals, updated_at, read_at FROM price WHERE pair = ?", arrayOf(p.key)).use { c ->
                    if (c.moveToFirst()) PriceRow(BigInteger(c.getString(0)), c.getInt(1), c.getLong(2), c.getLong(3)) else null
                }
                val answer = if (p.stable) app.flickwallet.data.price.StablePrice.shown(row) else row?.answer?.takeIf { it.signum() > 0 }
                answer?.let { p to it }
            }.toMap()
            return UsdPrices(answers)
        }

        internal fun spamRefs(db: SQLiteDatabase, walletId: Long, address: String, chain: ChainKind): SpamRules.Refs {
            fun list(sql: String, args: Array<String>?) = db.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            val scope = arrayOf(walletId.toString(), address)
            val assets = AssetId.sqlList(chain)
            val paid = list(
                "SELECT DISTINCT counterparty FROM tx WHERE wallet_id = ? AND address = ? AND asset IN $assets AND counterparty IS NOT NULL " +
                    "AND (($OWN_SEND_SQL AND status IN ('CONFIRMED','FINAL')) OR ($CHAIN_READ_SEND_SQL))",
                scope,
            )
            val unproven = list(
                "SELECT DISTINCT counterparty FROM tx WHERE wallet_id = ? AND address = ? AND asset IN $assets AND counterparty IS NOT NULL " +
                    "AND $CHAIN_READ_OUT_SQL AND status IN ('CONFIRMED','FINAL') AND tx_sender IS NULL " +
                    "AND amount <> '0' AND amount NOT LIKE '-%' AND error IS NOT '${TxRow.NOT_SENDER}'",
                scope,
            )
            val own = HashSet<String>().apply { if (address.isNotEmpty()) add(address) }
            own += list("SELECT address FROM account_key WHERE chain = ?", arrayOf(chain.name))
            own += list("SELECT DISTINCT address FROM balance WHERE asset IN $assets AND address <> ''", null)
            when (chain) {
                ChainKind.ETH, ChainKind.BNB -> own += list("SELECT address FROM wallets WHERE address IS NOT NULL", null)
                ChainKind.BTC -> own += Wallets.btcOwners(db).keys
                ChainKind.SOLANA, ChainKind.TRON -> Unit
            }
            return SpamRules.Refs.of(chain, paid, own, unproven)
        }

        const val META_DEAD_HORIZON = "dead_settled_below"
        const val DEAD_WATCH_MAX = 8

        const val META_BTC_RECEIVING = "btc_receiving"
        const val META_KEY_INVALIDATED = "key_invalidated"

        const val META_UNREAD_FROM = "hist_unread_from"
        const val META_UNREAD_TO = "hist_unread_to"

        const val META_GAP_LOGS_OK = "hist_gap_logs_ok"

        const val META_GAP_BS_OK = "hist_gap_bs_ok"

        const val META_GAP_BS_FROM = "hist_gap_bs_from"

        const val META_GAP_BS_FAILS = "hist_gap_bs_fails"
        const val META_BTC_PENDING_LISTED_BY = "btc_pending_listed_by"

        private val PER_WALLET = setOf("logs_scanned_to", "last_checked_ms", "last_finality_check", META_REJECTED_HORIZON, META_KEY_INVALIDATED, META_DEAD_HORIZON, "btc_scan_progress", META_BTC_PENDING_LISTED_BY, "btc_address_counts")

        private const val SKIP_CAP = 400

        internal const val META_TRON_HEAD = "hist_tron_balance_head"

        const val META_TRON_ZERO_SWEPT = "hist_tron_zero_swept"

        private val ETH_ASSETS = AssetId.sqlList(ChainKind.ETH)

        private val TRON_ASSETS = AssetId.sqlList(ChainKind.TRON)

        private val MINUS_ONE_OWN_ASSETS = ChainRules.assetsSql(ChainRules::minusOneIsOwnSend)

        private val FOLD_ASSETS = ChainRules.assetsSql(ChainRules::foldsCase)

        private val OWN_SEND_SQL = "direction = 'OUT' AND log_index = -1 AND (raw IS NOT NULL OR asset IN $MINUS_ONE_OWN_ASSETS)"

        private val CHAIN_READ_OUT_SQL = "direction = 'OUT' AND log_index >= -2 AND NOT (log_index = -1 AND (raw IS NOT NULL OR asset IN $MINUS_ONE_OWN_ASSETS))"

        private val CHAIN_READ_SEND_SQL = "$CHAIN_READ_OUT_SQL AND status IN ('CONFIRMED','FINAL') " +
            "AND tx_sender IS NOT NULL AND (tx_sender = address OR (asset IN $FOLD_ASSETS AND LOWER(tx_sender) = LOWER(address))) " +
            "AND amount <> '0' AND amount NOT LIKE '-%'"
        const val BTC_PLAN_PREFIX = "btc_plan_"
        const val TRON_PLAN_PREFIX = "tron_plan_"
        fun perWallet(key: String) = key.startsWith("bnb_") || key in PER_WALLET || key.startsWith("hist_") || key.startsWith(BTC_PLAN_PREFIX) || key.startsWith(TRON_PLAN_PREFIX) || key.startsWith("sol_plan_")
    }

    @Volatile var removed = false

    init { require(tronAccount == null || ChainRules.isAccount(tronAccount)) { "not an address" } }

    @Volatile var address: String = tronAccount.orEmpty()
        set(v) {
            check(tronAccount == null) { "operation account is immutable" }
            require(ChainRules.isAccount(v)) { "not an address" }
            field = v
        }

    private val w: String get() = "wallet_id = $walletId AND address = '$address'"


    suspend fun saveWallet(
        accountIndex: Int?,
        address: String?,
        createdBlock: Long?,
        nowMs: Long,
        name: String? = null,
        groupAddress: String? = null,
        nameAuto: Boolean = false,
    ) = store.write(setOf(Table.WALLET, Table.ACCOUNT, Table.NOTIFY)) { db ->
            if (removed) return@write
        NoticeBaselines.open(db, walletId, nowMs)
        val values = ContentValues().apply {
            put("account_index", accountIndex)
            put("address", address)
            put("created_block", createdBlock)
            put("created_at", nowMs)
            if (name != null) { put("name", name); putNull("name_n"); put("name_auto", if (nameAuto) 1 else 0) }
            if (groupAddress != null) put("phrase_id", groupAddress)
        }
        if (db.update("wallets", values, "id = $walletId", null) == 0) {
            values.put("id", walletId)
            values.put("position", walletId)
            if (name == null) {
                values.put("name", WalletRules.defaultNumberedName(accountIndex))
                values.put("name_n", (accountIndex ?: 0) + 1)
            }
            db.insertOrThrow("wallets", null, values)
            db.execSQL(
                "INSERT OR REPLACE INTO meta (key, value) SELECT 'next_wallet_id', CAST(MAX(COALESCE((SELECT CAST(value AS INTEGER) FROM meta WHERE key = 'next_wallet_id'), 1), ?) AS TEXT)",
                arrayOf<Any>(walletId + 1),
            )
        }
        if (address != null) this.address = address
    }

    suspend fun noteBaselineHead(
        head: Long,
        nowMs: Long = Clock.System.nowMs(),
        chain: ChainKind = ChainKind.ETH,
    ) = store.write(setOf(Table.NOTIFY), walletId) { db ->
        if (removed) return@write
        NoticeBaselines.noteHead(db, walletId, chain, head, nowMs)
    }

    suspend fun accountAddress(): String? = store.read { db ->
        db.rawQuery("SELECT address FROM wallets WHERE id = $walletId", null).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    }?.also { address = it }

    suspend fun accountIndex(): Int? = store.read { db ->
        db.rawQuery("SELECT account_index FROM wallets WHERE id = $walletId", null).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else null
        }
    }

    internal fun belongsTo(db: Store?) = store === db

    @JvmSynthetic internal suspend fun projectBalance(projection: Projection<AssetId>, clock: Clock, onUntimed: () -> Unit) {
        check(projection.id == walletId && projection.native == AssetId.ETH)
        check(projection.amounts.keys.all { it.chain == projection.native.chain })
        val block = projection.block
        val now = clock.nowMs()
        if (!projection.begin(this, if (block == null) null else balances()[projection.native]?.block)) return
        if (AssetId.ETH in projection.amounts) {
            val old = balances()[AssetId.ETH]
            projection.rise(old?.units, old?.block)?.let { amount ->
                val at = clock.nowMs()
                upsertTransfer(TxRow(
                    hash = "balance:${block ?: at}", logIndex = 0, direction = Direction.IN, asset = AssetId.ETH,
                    counterparty = null, amount = amount, status = TxStatus.CONFIRMED, block = block,
                    createdAt = at, updatedAt = at,
                ))
                if (block != null) onUntimed()
            }
        }
        store.project(projection, this, now, checkWalletExists)
    }

    suspend fun saveChainBalances(rows: List<BalanceRow>, height: Long, turn: CommitTurn): Long? {
        val chain = rows.first().asset.chain
        require(chain == ChainKind.SOLANA || chain == ChainKind.BNB)
        require(rows.all { it.asset.chain == chain && it.block == height })
        return store.write(setOf(Table.BALANCE), walletId, null, turn) { db ->
            if (missingWallet(db)) return@write Saved(Disposition.RETIRED, null)
            val old = readBalances(db)
            val previous = old.values.filter { it.asset.chain == chain }.mapNotNull { it.block }.maxOrNull()
            val changed = rows.filter { old[it.asset]?.units != it.units }
            if ((previous ?: 0) > height || changed.isEmpty()) return@write Saved(Disposition.RETAINED, previous)
            changed.forEach { r ->
                db.insertWithOnConflict(
                    "balance", null,
                    ContentValues().apply {
                        put("wallet_id", walletId)
                        put("address", address)
                        put("asset", r.asset.name)
                        put("units", r.units.toString())
                        put("block", r.block)
                        put("read_at", r.readAt)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            Saved(Disposition.WRITTEN, previous)
        }.predecessor
    }

    private class Saved(override val disposition: Disposition, override val predecessor: Long?) : SQLiteWriter.Effect

    private fun missingWallet(db: SQLiteDatabase) = removed || (checkWalletExists &&
        db.rawQuery("SELECT 1 FROM wallets WHERE id = $walletId", null).use { !it.moveToFirst() })

    suspend fun balances(): Map<AssetId, BalanceRow> = store.read(::readBalances)

    fun observeBalances(): Flow<Map<AssetId, BalanceRow>> = store.observe(setOf(Table.BALANCE), walletId, ::readBalances)

    private fun readBalances(db: SQLiteDatabase): Map<AssetId, BalanceRow> =
        db.rawQuery("SELECT asset, units, block, read_at FROM balance WHERE $w", null).use { c ->
            buildMap {
                while (c.moveToNext()) {
                    val a = AssetId.stored(c.getString(0)) ?: continue
                    put(a, BalanceRow(a, BigInteger(c.getString(1)), c.longOrNull(2), c.getLong(3)))
                }
            }
        }

    suspend fun savePrice(pair: String, row: PriceRow) = store.write(setOf(Table.PRICE)) { db ->
        db.insertWithOnConflict(
            "price", null,
            ContentValues().apply {
                put("pair", pair)
                put("answer", row.answer.toString())
                put("decimals", row.decimals)
                put("updated_at", row.updatedAtSec)
                put("read_at", row.readAt)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun observePrice(pair: String): Flow<PriceRow?> = store.observe(setOf(Table.PRICE)) { db -> readPrice(db, pair) }

    suspend fun price(pair: String): PriceRow? = store.read { db -> readPrice(db, pair) }

    private fun readPrice(db: SQLiteDatabase, pair: String): PriceRow? = run {
        db.rawQuery("SELECT answer, decimals, updated_at, read_at FROM price WHERE pair = ?", arrayOf(pair)).use { c ->
            if (c.moveToFirst()) PriceRow(BigInteger(c.getString(0)), c.getInt(1), c.getLong(2), c.getLong(3)) else null
        }
    }

    @JvmSynthetic internal suspend fun storeSigned(write: SendService.SignedWrite) {
        val row = write.consume(this)
        val from = if (write.speedUp) setOf(TxStatus.PENDING) else setOf(TxStatus.UNSEEN, TxStatus.DROPPED)
        insertSigned(row, write.supersedes, from, true)
    }

    private suspend fun insertSigned(
        row: TxRow, supersedes: String?, supersedeFrom: Set<TxStatus>, refuseHeldNonce: Boolean,
    ) = store.write(setOf(Table.TX), walletId) { db ->
            if (removed) return@write
        require(row.direction == Direction.OUT && row.status == TxStatus.SIGNED)
        if (refuseHeldNonce && row.nonce != null) {
            val held = db.rawQuery(
                "SELECT 1 FROM tx WHERE $w AND asset IN ${AssetId.sqlList(row.asset.chain)} AND log_index = -1 AND status IN ('SIGNED','PENDING') AND nonce = ? AND hash != ?",
                arrayOf(row.nonce.toString(), supersedes ?: row.hash),
            ).use { it.moveToFirst() }
            if (held) throw NonceHeldException()
        }
        db.insertOrThrow("tx", null, row.toValues())
        if (supersedes != null) {
            val hit = db.update(
                "tx",
                ContentValues().apply {
                    put("status", TxStatus.SUPERSEDED.name)
                    put("replaced_by", row.hash)
                    put("updated_at", row.createdAt)
                },
                "$w AND asset IN ${AssetId.sqlList(row.asset.chain)} AND hash = ? AND log_index = -1 AND status IN (${supersedeFrom.joinToString(",") { "'${it.name}'" }})", arrayOf(supersedes),
            )
            check(hit == 1) { "the send to supersede is no longer unsent" }
        }
    }

    suspend fun upsertTransfer(row: TxRow) = store.write(setOf(Table.TX), walletId) { db ->
        if (missingWallet(db)) return@write
        val ownSend = row.direction == Direction.OUT &&
            db.rawQuery("SELECT 1 FROM tx WHERE $w AND hash = ? AND log_index = -1", arrayOf(row.hash)).use { it.moveToFirst() }
        if (ownSend) return@write
        if (SpamRules.dropAtWrite(row)) return@write
        db.insertWithOnConflict("tx", null, row.toValues(), SQLiteDatabase.CONFLICT_IGNORE).let { id ->
            if (id == -1L) {
                val matched = db.update(
                    "tx",
                    ContentValues().apply {
                        put("block", row.block)
                        put("block_hash", row.blockHash)
                        put("status", row.status.name)
                        put("updated_at", row.updatedAt)
                    },
                    "$w AND hash = ? AND log_index = ? AND direction = ? AND asset = ?", arrayOf(row.hash, row.logIndex.toString(), row.direction.name, row.asset.name),
                )
                check(matched == 1) { "transfer was neither inserted nor updated" }
            }
        }
        fillTimeFromCache(db, row.hash)
    }

    private fun fillTimeFromCache(db: SQLiteDatabase, hash: String) = db.execSQL(
        "UPDATE tx SET block_time = (SELECT time FROM block_time b WHERE b.block = tx.block LIMIT 1) " +
            "WHERE $w AND hash = ? AND asset IN $ETH_ASSETS AND block IS NOT NULL AND block_time IS NULL",
        arrayOf<Any>(hash),
    )

    suspend fun insertHistory(rows: List<TxRow>, @Suppress("UNUSED_PARAMETER") stage: Boolean = true): Int {
        if (rows.isEmpty()) return 0
        return store.write(setOf(Table.TX), walletId) { db ->
            if (removed) return@write 0
            var added = 0
            for (row in rows) {
                val ownSend = row.direction == Direction.OUT &&
                    db.rawQuery("SELECT 1 FROM tx WHERE $w AND hash = ? AND log_index = -1", arrayOf(row.hash)).use { it.moveToFirst() }
                if (ownSend || SpamRules.dropAtWrite(row)) continue
                val id = db.insertWithOnConflict("tx", null, row.toValues(), SQLiteDatabase.CONFLICT_IGNORE)
                if (id != -1L) added++
                else check(db.rawQuery(
                    "SELECT 1 FROM tx WHERE $w AND hash=? AND log_index=? AND direction=? AND asset=?",
                    arrayOf(row.hash, row.logIndex.toString(), row.direction.name, row.asset.name),
                ).use { it.moveToFirst() }) { "history occurrence was not stored" }
            }
            added
        }
    }

    suspend fun progress(source: String, stream: String): HistoryProgress? = store.read { db ->
        db.rawQuery("SELECT * FROM history_progress WHERE $w AND source = ? AND stream = ?", arrayOf(source, stream)).use { c ->
            if (!c.moveToFirst()) return@use null
            val ix = { n: String -> c.getColumnIndexOrThrow(n) }
            HistoryProgress(
                source, stream, c.longOrNull(ix("newest_block")), c.stringOrNull(ix("next_page")), c.getInt(ix("done")) == 1,
                c.longOrNull(ix("oldest_time")), c.getLong(ix("fetched")), c.longOrNull(ix("top_block")), c.longOrNull(ix("low_block")),
            )
        }
    }

    suspend fun saveProgress(p: HistoryProgress, nowMs: Long) = store.write(setOf(Table.HISTORY_PROGRESS), walletId) { db ->
            if (removed) return@write
        val stored = db.insertWithOnConflict(
            "history_progress", null,
            ContentValues().apply {
                put("wallet_id", walletId)
                put("address", address)
                put("source", p.source)
                put("stream", p.stream)
                put("newest_block", p.newestBlock)
                put("next_page", p.nextPage)
                put("done", if (p.done) 1 else 0)
                put("oldest_time", p.oldestTime)
                put("fetched", p.fetched)
                put("top_block", p.topBlock)
                put("low_block", p.lowBlock)
                put("updated_at", nowMs)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        check(stored != -1L) { "history progress was not stored" }
    }

    suspend fun blockTimes(chainId: Long, blocks: Collection<Long>): Map<Long, Long> = if (blocks.isEmpty()) emptyMap() else store.read { db ->
        blocks.mapNotNull { b ->
            db.rawQuery("SELECT time FROM block_time WHERE chain_id = ? AND block = ?", arrayOf(chainId.toString(), b.toString()))
                .use { c -> if (c.moveToFirst()) b to c.getLong(0) else null }
        }.toMap()
    }

    suspend fun saveBlockTimes(chainId: Long, times: Map<Long, Long>) {
        if (times.isEmpty()) return
        store.write(setOf(Table.BLOCK_TIME, Table.TX)) { db ->
            times.forEach { (b, t) ->
                db.insertWithOnConflict(
                    "block_time", null,
                    ContentValues().apply {
                        put("chain_id", chainId)
                        put("block", b)
                        put("time", t)
                    },
                    SQLiteDatabase.CONFLICT_IGNORE,
                )
                db.execSQL("UPDATE tx SET block_time = ? WHERE asset IN $ETH_ASSETS AND block = ? AND block_time IS NULL", arrayOf<Any>(t, b))
            }
        }
    }

    suspend fun blocksMissingTime(limit: Int): List<Long> = store.read { db ->
        db.rawQuery("SELECT DISTINCT block FROM tx WHERE asset IN $ETH_ASSETS AND block IS NOT NULL AND block_time IS NULL ORDER BY block DESC LIMIT $limit", null)
            .use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }
    }

    suspend fun deleteBalanceRowsUpTo(block: Long) = store.write(setOf(Table.TX), walletId) { db ->
            if (removed) return@write
        db.delete("tx", "$w AND asset = 'ETH' AND hash LIKE 'balance:%' AND block IS NOT NULL AND block <= ?", arrayOf(block.toString()))
    }

    suspend fun removeTransfer(hash: String, logIndex: Long) = store.write(setOf(Table.TX), walletId) { db ->
            if (removed) return@write
        db.delete("tx", "$w AND asset IN $ETH_ASSETS AND hash = ? AND log_index = ? AND log_index >= 0", arrayOf(hash, logIndex.toString()))
    }

    suspend fun updateStatus(
        hash: String,
        status: TxStatus,
        nowMs: Long,
        block: Long? = null,
        blockHash: String? = null,
        fee: BigInteger? = null,
        error: String? = null,
        onlyFrom: Set<TxStatus>? = null,
        clearStreak: Boolean = !status.inFlight,
    ): Boolean = store.write(setOf(Table.TX), walletId) { db ->
            if (removed) return@write false
        val guard = (onlyFrom?.joinToString(",", " AND status IN (", ")") { "'${it.name}'" } ?: "") +
            if (status == TxStatus.EXPIRED) " AND asset NOT IN $TRON_ASSETS" else ""
        db.update(
            "tx",
            ContentValues().apply {
                put("status", status.name)
                put("updated_at", nowMs)
                if (block != null) put("block", block)
                if (blockHash != null) put("block_hash", blockHash)
                if (fee != null) {
                    put("fee", fee.toString())
                    putNull("pending_fee_estimate")
                }
                if (error != null) put("error", error)
                if (clearStreak) {
                    put("unknown_checks", 0)
                    put("unknown_ms", 0)
                    putNull("unknown_at")
                }
            },
            "$w AND hash = ? AND log_index = -1$guard", arrayOf(hash),
        ).also { if (block != null) fillTimeFromCache(db, hash) } > 0
    }

    suspend fun finalize(row: TxRow, nowMs: Long): Boolean = store.write(setOf(Table.TX), walletId) { db ->
        if (removed) return@write false
        db.update(
            "tx", ContentValues().apply { put("status", TxStatus.FINAL.name); put("updated_at", nowMs) },
            "$w AND id = ? AND status = 'CONFIRMED'", arrayOf(row.id.toString()),
        ) > 0
    }

    suspend fun feeMissing(limit: Int, chain: ChainKind? = null): List<TxRow> = store.read { db ->
        db.rawQuery(
            "SELECT * FROM tx WHERE $w AND asset IN ${AssetId.sqlList(chain)} AND direction = 'OUT' AND fee IS NULL AND error IS NOT '${TxRow.NOT_SENDER}' AND status IN ('CONFIRMED','FINAL','FAILED') ORDER BY created_at DESC LIMIT $limit",
            null,
        ).use { c -> c.rows() }
    }

    suspend fun setFee(hash: String, fee: BigInteger, chain: ChainKind) = store.write(setOf(Table.TX), walletId) { db ->
        if (removed) return@write
        db.update("tx", ContentValues().apply { put("fee", fee.toString()) }, "$w AND asset IN ${AssetId.sqlList(chain)} AND hash = ? AND fee IS NULL", arrayOf(hash))
    }

    suspend fun markNotSender(hash: String, chain: ChainKind) = store.write(setOf(Table.TX), walletId) { db ->
        if (removed) return@write
        db.update("tx", ContentValues().apply { put("error", TxRow.NOT_SENDER) }, "$w AND asset IN ${AssetId.sqlList(chain)} AND hash = ? AND fee IS NULL AND error IS NULL", arrayOf(hash))
    }

    suspend fun ownSend(hash: String): TxRow? = store.read { db ->
        db.rawQuery("SELECT * FROM tx WHERE $w AND hash = ? AND log_index = -1", arrayOf(hash)).use { c -> c.rows().firstOrNull() }
    }

    suspend fun saveStreak(hash: String, checks: Int, ms: Long, at: Long?): Boolean = store.write(setOf(Table.TX), walletId) { db ->
        if (removed) return@write false
        db.update(
            "tx",
            ContentValues().apply {
                put("unknown_checks", checks)
                put("unknown_ms", ms)
                if (at == null) putNull("unknown_at") else put("unknown_at", at)
            },
            "$w AND hash = ? AND log_index = -1 AND status IN ('SIGNED','PENDING','UNSEEN')", arrayOf(hash),
        ) > 0
    }

    suspend fun markDropped(hash: String, nowMs: Long, checks: Int, ms: Long, chain: ChainKind): Boolean = store.write(setOf(Table.TX), walletId) { db ->
        if (removed) return@write false
        db.compileStatement(
            "UPDATE tx SET status = 'DROPPED', updated_at = ?, unknown_checks = ?, unknown_ms = ?, unknown_at = ? " +
                "WHERE $w AND asset IN ${AssetId.sqlList(chain)} AND hash = ? AND log_index = -1 AND status IN ('SIGNED','PENDING','UNSEEN') AND nonce IS NOT NULL " +
                "AND NOT EXISTS (SELECT 1 FROM tx h WHERE h.wallet_id = tx.wallet_id AND h.address = tx.address AND h.log_index = -1 " +
                "AND h.asset IN ${AssetId.sqlList(chain)} AND h.status IN ('SIGNED','PENDING','UNSEEN') AND h.nonce > tx.nonce)",
        ).use { st ->
            st.bindLong(1, nowMs)
            st.bindLong(2, checks.toLong())
            st.bindLong(3, ms)
            st.bindLong(4, nowMs)
            st.bindString(5, hash)
            st.executeUpdateDelete() > 0
        }.also { dropped ->
            if (dropped) db.execSQL(
                "UPDATE tx SET status = 'PENDING', updated_at = ?, unknown_checks = 0, unknown_ms = 0, unknown_at = NULL " +
                    "WHERE $w AND log_index = -1 AND replaced_by = ? AND status = 'SUPERSEDED'",
                arrayOf<Any>(nowMs, hash),
            )
        }
    }

    suspend fun replaceNonceSiblings(hash: String, nonce: Long, nowMs: Long, chain: ChainKind) = store.write(setOf(Table.TX), walletId) { db ->
        if (removed) return@write
        db.update(
            "tx",
            ContentValues().apply {
                put("status", TxStatus.REPLACED.name)
                put("updated_at", nowMs)
                put("error", TxRow.OWN_PAIR)
                put("unknown_checks", 0)
                put("unknown_ms", 0)
                putNull("unknown_at")
            },
            "$w AND asset IN ${AssetId.sqlList(chain)} AND log_index = -1 AND nonce = ? AND hash != ? AND status IN ('SIGNED','PENDING','UNSEEN','SUPERSEDED','DROPPED')",
            arrayOf(nonce.toString(), hash),
        )
    }

    suspend fun reusable(latestNonce: Long, chain: ChainKind = ChainKind.ETH): List<TxRow> = store.read { db ->
        db.rawQuery(
            "SELECT * FROM tx WHERE $w AND asset IN ${AssetId.sqlList(chain)} AND log_index = -1 AND status IN ('UNSEEN','DROPPED') AND nonce IS NOT NULL AND nonce >= ? " +
                "AND NOT EXISTS (SELECT 1 FROM tx h WHERE h.wallet_id = tx.wallet_id AND h.address = tx.address AND h.log_index = -1 " +
                "AND h.asset IN ${AssetId.sqlList(chain)} AND h.status IN ('SIGNED','PENDING') AND h.nonce = tx.nonce) ORDER BY nonce, created_at",
            arrayOf(latestNonce.toString()),
        ).use { c -> c.rows() }
    }

    suspend fun deadWatch(limit: Int = DEAD_WATCH_MAX, chain: ChainKind = ChainKind.ETH): List<TxRow> {
        val horizon = meta(horizonKey(chain, META_DEAD_HORIZON))?.toLongOrNull() ?: 0L
        return store.read { db ->
            db.rawQuery(
                "SELECT * FROM tx WHERE $w AND asset IN ${AssetId.sqlList(chain)} AND log_index = -1 AND status IN ('DROPPED','REPLACED','SUPERSEDED') AND nonce IS NOT NULL AND nonce >= ? " +
                    "ORDER BY nonce, created_at LIMIT $limit",
                arrayOf(horizon.toString()),
            ).use { c -> c.rows() }
        }
    }

    suspend fun rejectReplacement(hash: String, nowMs: Long, error: String?, onlyFrom: Set<TxStatus>, restoreTo: TxStatus = TxStatus.UNSEEN): Boolean = store.write(setOf(Table.TX), walletId) { db ->
        if (removed) return@write false
        val guard = onlyFrom.joinToString(",", " AND status IN (", ")") { "'${it.name}'" }
        val moved = db.update(
            "tx",
            ContentValues().apply {
                put("status", TxStatus.REJECTED.name)
                put("updated_at", nowMs)
                if (error != null) put("error", error)
            },
            "$w AND hash = ? AND log_index = -1$guard", arrayOf(hash),
        ) > 0
        if (moved) {
            db.update(
                "tx",
                ContentValues().apply {
                    put("status", restoreTo.name)
                    put("updated_at", nowMs)
                    put("unknown_checks", 0)
                    put("unknown_ms", 0)
                    putNull("unknown_at")
                },
                "$w AND replaced_by = ? AND log_index = -1 AND status = 'SUPERSEDED'", arrayOf(hash),
            )
        }
        moved
    }

    private fun horizonKey(chain: ChainKind, key: String) = when (chain) {
        ChainKind.ETH -> key
        ChainKind.BNB -> "bnb_$key"
        else -> error("No EVM nonce for $chain")
    }

    suspend fun raiseDeadHorizon(nonce: Long, chain: ChainKind) {
        if (nonce > (meta(horizonKey(chain, META_DEAD_HORIZON))?.toLongOrNull() ?: 0L)) putMeta(horizonKey(chain, META_DEAD_HORIZON), nonce.toString())
    }

    suspend fun watched(chain: ChainKind? = null): List<TxRow> = store.read { db ->
        db.rawQuery(
            "SELECT * FROM tx WHERE $w AND asset IN ${AssetId.sqlList(chain)} AND log_index = -1 AND status IN ('SIGNED','PENDING','UNSEEN','CONFIRMED') ORDER BY created_at",
            null,
        ).use { c -> c.rows() }
    }

    internal suspend fun recentEndedSolana(since: Long): List<TxRow> = store.read { db ->
        db.rawQuery(
            "SELECT * FROM tx WHERE $w AND log_index = -1 AND status IN ('EXPIRED','REJECTED') " +
                "AND asset IN ('SOL','USDC_SOL','USDT_SOL') AND updated_at >= ? ORDER BY updated_at DESC LIMIT 64",
            arrayOf(since.toString()),
        ).use { c -> c.rows() }
    }

    suspend fun confirmed(chain: ChainKind = ChainKind.ETH): List<TxRow> = store.read { db ->
        db.rawQuery("SELECT * FROM tx WHERE $w AND asset IN ${AssetId.sqlList(chain)} AND status = 'CONFIRMED' ORDER BY block, created_at", null).use { c -> c.rows() }
    }

    suspend fun supersededWatch(chain: ChainKind = ChainKind.ETH): List<TxRow> {
        val horizon = rejectedHorizon(chain)
        return store.read { db ->
        db.rawQuery(
            "SELECT DISTINCT o.* FROM tx o JOIN tx n ON n.log_index = -1 AND n.wallet_id = o.wallet_id AND n.address = o.address AND n.hash != o.hash " +
                "AND n.asset IN ${AssetId.sqlList(chain)} AND o.asset IN ${AssetId.sqlList(chain)} AND (n.nonce = o.nonce OR n.hash = o.replaced_by) " +
                "WHERE o.wallet_id = $walletId AND o.address = '$address' AND o.log_index = -1 AND o.status = 'SUPERSEDED' AND (n.status IN ('SIGNED','PENDING','UNSEEN') " +
                "OR (n.status = 'REJECTED' AND n.hash = o.replaced_by AND o.nonce >= ?))",
            arrayOf(horizon.toString()),
        ).use { c -> c.rows() }
        }
    }

    suspend fun rejectedWatch(chain: ChainKind = ChainKind.ETH): List<TxRow> {
        val horizon = rejectedHorizon(chain)
        return store.read { db ->
            db.rawQuery(
                "SELECT * FROM tx WHERE $w AND asset IN ${AssetId.sqlList(chain)} AND log_index = -1 AND status = 'REJECTED' AND nonce IS NOT NULL AND nonce >= ? ORDER BY nonce",
                arrayOf(horizon.toString()),
            ).use { c -> c.rows() }
        }
    }

    suspend fun rejectedHorizon(chain: ChainKind = ChainKind.ETH): Long = meta(horizonKey(chain, META_REJECTED_HORIZON))?.toLongOrNull() ?: 0L

    suspend fun raiseRejectedHorizon(nonce: Long, chain: ChainKind) {
        if (nonce > rejectedHorizon(chain)) putMeta(horizonKey(chain, META_REJECTED_HORIZON), nonce.toString())
    }

    fun observeActivity(limit: Int = 200): Flow<List<TxRow>> = store.observe(setOf(Table.TX, Table.PRICE), walletId) { db -> readActivity(db, limit).rows }

    fun observeTransaction(id: Long): Flow<TxRow?> = store.observe(setOf(Table.TX), walletId) { db ->
        db.rawQuery("SELECT * FROM tx WHERE wallet_id = $walletId AND id = ?", arrayOf(id.toString())).use { c -> c.rows().firstOrNull() }
    }

    fun observeActivityRows(limit: Int = 200): Flow<ActivityRows> = store.observe(setOf(Table.TX, Table.PRICE), walletId) { db ->
        val read = readActivity(db, limit)
        val rows = read.rows
        val nonces = rows.filter {
            it.logIndex == -1L && it.direction == Direction.OUT && it.nonce != null &&
                (it.status == TxStatus.DROPPED || it.status == TxStatus.REPLACED || it.status == TxStatus.SUPERSEDED)
        }.map { it.nonce!! }.distinct()
        val peers = if (nonces.isEmpty()) emptyList() else db.rawQuery(
            "SELECT * FROM tx WHERE $w AND log_index = -1 AND direction = 'OUT' AND nonce IN (${nonces.joinToString(",")})",
            null,
        ).use { c -> c.rows() }
        ActivityRows(rows, peers, read.hidden)
    }

    private fun readActivity(db: SQLiteDatabase, limit: Int): ActivityRows {
        val base = "$w AND ${TxRow.SHOWN_SQL} AND $PLACEHOLDER_SHOWN_SQL"
        val prices = usdPrices(db)
        val cand = SpamRules.candidateSql(prices)
        val real = db.rawQuery("SELECT * FROM tx WHERE $base AND NOT $cand $ORDER LIMIT $limit", null).use { c -> c.rows() }
        val floor = if (real.size < limit) null else real.last().at
        val dust = db.rawQuery(
            "SELECT * FROM tx WHERE $base AND $cand" + (floor?.let { " AND COALESCE(block_time, created_at) >= $it" } ?: "") + " $ORDER LIMIT $DUST_CAP",
            null,
        ).use { c -> c.rows() }
        if (dust.isEmpty()) return ActivityRows(real)
        val (shown, hidden) = classify(db, dust, prices)
        val rows = if (shown.isEmpty()) real else (real + shown).sortedWith(NEWEST_FIRST)
        return ActivityRows(rows, hidden = hidden)
    }

    private fun classify(db: SQLiteDatabase, dust: List<TxRow>, prices: UsdPrices?): Pair<List<TxRow>, List<HiddenTx>> {
        val refs = HashMap<ChainKind, SpamRules.Refs>()
        val shown = ArrayList<TxRow>()
        val hidden = ArrayList<HiddenTx>()
        for (t in dust) {
            val r = SpamRules.reason(t, refs.getOrPut(t.asset.chain) { spamRefs(db, walletId, address, t.asset.chain) }, prices)
            if (r == null) shown += t else hidden += HiddenTx(t, r)
        }
        return shown to hidden
    }

    fun observeRecent(limit: Int = 5): Flow<List<TxRow>> = store.observe(setOf(Table.TX, Table.PRICE), walletId) { db ->
        val base = "$w AND ${TxRow.SHOWN_SQL} AND NOT (direction = 'IN' AND amount = '0') AND $PLACEHOLDER_SHOWN_SQL"
        val prices = usdPrices(db)
        val cand = SpamRules.candidateSql(prices)
        val real = db.rawQuery(
            "SELECT * FROM tx WHERE $base AND NOT $cand " +
                "ORDER BY (direction = 'OUT' AND log_index = -1 AND status IN ('SIGNED','PENDING','UNSEEN')) DESC, " +
                "COALESCE(block_time, created_at) DESC, id DESC LIMIT ${limit * 4}",
            null,
        ).use { c -> c.rows() }
        val floor = if (real.size < limit * 4) null else real.last().at
        val dust = db.rawQuery(
            "SELECT * FROM tx WHERE $base AND $cand" + (floor?.let { " AND COALESCE(block_time, created_at) >= $it" } ?: "") + " $ORDER LIMIT $DUST_CAP",
            null,
        ).use { c -> c.rows() }
        val shownDust = if (dust.isEmpty()) emptyList() else classify(db, dust, prices).first.take(limit * 4)
        val window = if (shownDust.isEmpty()) real else {
            val inFlight = { r: TxRow -> r.direction == Direction.OUT && r.logIndex == -1L && r.status.inFlight }
            (real + shownDust).sortedWith(compareByDescending<TxRow> { inFlight(it) }.then(NEWEST_FIRST)).take(limit * 4)
        }
        val nonces = window.filter { it.logIndex == -1L && it.direction == Direction.OUT && it.nonce != null }.map { it.nonce!! }.distinct()
        val siblings = if (nonces.isEmpty()) emptyList() else db.rawQuery(
            "SELECT * FROM tx WHERE $w AND log_index = -1 AND direction = 'OUT' AND nonce IN (${nonces.joinToString(",")})",
            null,
        ).use { c -> c.rows() }
        VisibleRows.window(window, siblings, limit)
    }

    suspend fun activity(limit: Int = 200): List<TxRow> = store.read { db ->
        db.rawQuery("SELECT * FROM tx WHERE $w ORDER BY COALESCE(block_time, created_at) DESC, id DESC LIMIT $limit", null)
            .use { c -> c.rows() }
    }

    suspend fun allRows(limit: Int = 200): List<TxRow> = store.read { db ->
        db.rawQuery("SELECT * FROM tx WHERE $w ORDER BY COALESCE(block_time, created_at) DESC, id DESC LIMIT $limit", null).use { c -> c.rows() }
    }

    suspend fun sentByThisWallet(id: Long): Boolean = store.read { db ->
        db.rawQuery("SELECT 1 FROM tx WHERE $w AND id = ? AND (($OWN_SEND_SQL) OR ($CHAIN_READ_SEND_SQL)) LIMIT 1", arrayOf(id.toString()))
            .use { it.moveToFirst() }
    }

    suspend fun bookEvidence(id: Long, network: app.flickwallet.core.Network, expected: TxRow? = null): app.flickwallet.core.AddressBookCore.Evidence? = store.read { db ->
        bookEvidence(db, id, network, expected)
    }

    internal fun bookEvidence(db: SQLiteDatabase, id: Long, network: app.flickwallet.core.Network, expected: TxRow? = null): app.flickwallet.core.AddressBookCore.Evidence? {
        val row = db.rawQuery("SELECT * FROM tx WHERE $w AND id = ? LIMIT 1", arrayOf(id.toString())).use { c -> c.rows() }.firstOrNull()
            ?: return null
        if (expected != null && (BookEvidence.key(row) != BookEvidence.key(expected) ||
                row.counterparty != expected.counterparty || row.direction != expected.direction ||
                row.status != expected.status || row.amount != expected.amount ||
                row.txSender != expected.txSender || row.signedHere != expected.signedHere)) return null
        val (ownSend, signerIsWallet) = db.rawQuery(
            "SELECT ($OWN_SEND_SQL), (tx_sender IS NOT NULL AND (tx_sender = address OR (asset IN $FOLD_ASSETS AND LOWER(tx_sender) = LOWER(address)))) " +
                "FROM tx WHERE $w AND id = ?",
            arrayOf(id.toString()),
        ).use { c -> if (c.moveToFirst()) (c.getInt(0) == 1) to (c.getInt(1) == 1) else return null }
        val own = if (row.asset.chain == ChainKind.BTC) {
            db.rawQuery("SELECT address FROM btc_own WHERE wallet_id = $walletId", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        } else {
            listOf(address)
        }
        return BookEvidence.of(row, ownSend, signerIsWallet, network, own)
    }

    suspend fun bookEvidenceByKey(key: String, network: app.flickwallet.core.Network): app.flickwallet.core.AddressBookCore.Evidence? {
        val parts = key.split(":")
        if (parts.size != 3) return null
        val index = parts[2].toLongOrNull() ?: return null
        val id = store.read { db ->
            db.rawQuery("SELECT id FROM tx WHERE $w AND asset = ? AND hash = ? AND log_index = ? LIMIT 1", arrayOf(parts[0], parts[1], index.toString()))
                .use { c -> if (c.moveToFirst()) c.getLong(0) else null }
        } ?: return null
        return bookEvidence(id, network)
    }

    suspend fun counterparties(chain: ChainKind? = null): List<Counterparty> = store.read { db ->
        val scope = chain?.let { "AND asset IN ${AssetId.sqlList(it)}" }.orEmpty()
        val ownSendMined = "$OWN_SEND_SQL AND status IN ('CONFIRMED','FINAL')"
        val chainReadSend = CHAIN_READ_SEND_SQL
        db.rawQuery(
            "SELECT counterparty, MAX(($ownSendMined) OR ($chainReadSend)), " +
                "MAX(COALESCE(block_time, CASE WHEN log_index = -1 AND raw IS NOT NULL THEN created_at ELSE 0 END)) FROM tx " +
                "WHERE $w $scope AND counterparty IS NOT NULL GROUP BY counterparty",
            null,
        ).use { c -> buildList { while (c.moveToNext()) add(Counterparty(c.getString(0), c.getInt(1) == 1, c.getLong(2))) } }
    }.groupBy { if (it.address.startsWith("0x", ignoreCase = true)) it.address.lowercase() else it.address }.values.map { same ->
        Counterparty(
            address = same.firstOrNull { it.address != it.address.lowercase() }?.address ?: same.first().address,
            sentTo = same.any { it.sentTo },
            lastAt = same.maxOf { it.lastAt },
        )
    }.sortedByDescending { it.lastAt }

    suspend fun sendersMissing(chain: ChainKind, limit: Int, skip: Collection<String> = emptyList()): List<TxRow> = store.read { db ->
        val skipped = skip.take(SKIP_CAP)
        val clause = if (skipped.isEmpty()) "" else " AND hash NOT IN (${skipped.joinToString(",") { "?" }})"
        db.rawQuery(
            "SELECT * FROM tx WHERE $w AND asset IN ${AssetId.sqlList(chain)} AND $CHAIN_READ_OUT_SQL AND amount <> '0' " +
                "AND tx_sender IS NULL AND status IN ('CONFIRMED','FINAL')$clause " +
                "ORDER BY COALESCE(block_time, created_at) DESC LIMIT $limit",
            skipped.toTypedArray(),
        ).use { c -> c.rows() }
    }

    suspend fun setTxSender(row: TxRow, sender: String) = store.write(setOf(Table.TX), walletId) { db ->
        if (removed) return@write
        db.update(
            "tx", ContentValues().apply { put("tx_sender", sender) },
            "$w AND hash = ? AND log_index = ? AND direction = ? AND asset = ? AND tx_sender IS NULL",
            arrayOf(row.hash, row.logIndex.toString(), row.direction.name, row.asset.name),
        )
    }

    suspend fun revertFrom(chain: ChainKind, block: Long, nowMs: Long) =
        store.write(setOf(Table.TX, Table.WALLET_META, Table.HISTORY_PROGRESS)) { db ->
        require(chain == ChainKind.ETH || chain == ChainKind.BNB)
        val assets = AssetId.sqlList(chain)
        if (chain == ChainKind.BNB) {
            val source = app.flickwallet.data.sync.BnbSync.SOURCE
            db.delete("history_progress", "source = ? AND low_block >= ?", arrayOf(source, block.toString()))
            db.execSQL("UPDATE history_progress SET top_block = ? WHERE source = ? AND top_block >= ?",
                arrayOf<Any>(block - 1, source, block))
        } else {
            db.execSQL(
                "UPDATE wallet_meta SET value = CAST(? AS TEXT) WHERE key = 'logs_scanned_to' AND CAST(value AS INTEGER) >= ?",
                arrayOf<Any>(block - 1, block),
            )
        }
        db.execSQL(
            "UPDATE tx SET status = 'PENDING', block = NULL, block_hash = NULL, updated_at = ? " +
                "WHERE asset IN $assets AND log_index = -1 AND block >= ? AND status IN ('CONFIRMED','FAILED')",
            arrayOf<Any>(nowMs, block),
        )
        db.delete("tx", "asset IN $assets AND log_index >= 0 AND block >= ?", arrayOf(block.toString()))
        db.execSQL("UPDATE tx SET tx_sender = NULL WHERE asset IN $assets AND log_index < -1 AND block >= ?", arrayOf<Any>(block))
    }

    suspend fun recordHead(
        number: Long,
        hash: String,
        chainId: Long? = null,
        timeMs: Long? = null,
    ) {
        val timed = store.write(setOf(Table.LIVE_CURSOR, Table.META, Table.BLOCK_TIME)) { db -> recordHeadIn(db, number, hash, chainId, timeMs) }
        if (timed > 0) store.announce(setOf(Table.TX))
    }

    private fun recordHeadIn(db: SQLiteDatabase, number: Long, hash: String, chainId: Long?, timeMs: Long?): Int {
        var timed = 0
        if (chainId != null && timeMs != null && timeMs > 0) {
            db.insertWithOnConflict(
                "block_time", null,
                ContentValues().apply {
                    put("chain_id", chainId)
                    put("block", number)
                    put("time", timeMs)
                },
                SQLiteDatabase.CONFLICT_IGNORE,
            )
            timed = db.update("tx", ContentValues().apply { put("block_time", timeMs) }, "asset IN $ETH_ASSETS AND block = ? AND block_time IS NULL", arrayOf(number.toString()))
        }
        db.insertWithOnConflict(
            "live_cursor", null,
            ContentValues().apply {
                put("number", number)
                put("hash", hash)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        db.delete("live_cursor", "number <= ?", arrayOf((number - 64).toString()))
        return timed
    }

    suspend fun blockHash(number: Long): String? = store.read { db ->
        db.rawQuery("SELECT hash FROM live_cursor WHERE number = ?", arrayOf(number.toString())).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    suspend fun lastSeenBlock(): Long? = store.read { db ->
        db.rawQuery("SELECT MAX(number) FROM live_cursor", null).use { c -> if (c.moveToFirst()) c.longOrNull(0) else null }
    }

    suspend fun dropHeadsAfter(number: Long) = store.write(setOf(Table.LIVE_CURSOR)) { db ->
        db.delete("live_cursor", "number > ?", arrayOf(number.toString()))
    }

    suspend fun saveAddedEndpoints(
        list: List<EndpointConfig>,
        chain: ChainKind = ChainKind.ETH,
    ) = store.write(setOf(Table.ENDPOINT)) { db ->
        require(list.none { it.kind == EndpointKind.OWN }) { "own endpoint must not be stored in plaintext" }
        db.delete("endpoint", "chain = ? AND kind IN ${EndpointKind.entries.joinToString(",", "(", ")") { "'${it.name}'" }}", arrayOf(chain.name))
        list.forEachIndexed { i, e ->
            db.insert(
                "endpoint", null,
                ContentValues().apply {
                    put("id", e.id)
                    put("chain", chain.name)
                    put("http_url", e.httpUrl)
                    put("ws_url", e.wsUrl)
                    put("kind", e.kind.name)
                    put("max_batch", e.maxBatch)
                    put("logs_range", e.logsRange)
                    put("rate", e.ratePerSecond)
                    put("burst", e.burst)
                    put("position", i)
                },
            )
        }
    }

    suspend fun addedEndpoints(
        chain: ChainKind = ChainKind.ETH,
    ): List<EndpointConfig> = store.read { db ->
        db.rawQuery("SELECT id, http_url, ws_url, kind, max_batch, logs_range, rate, burst FROM endpoint WHERE chain = ? ORDER BY position", arrayOf(chain.name)).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val kind = storedEnum<EndpointKind>(c.getString(3)) ?: continue
                    add(
                        EndpointConfig(
                            c.getString(0), c.getString(1), c.stringOrNull(2), kind,
                            c.getInt(4), c.getLong(5), c.getDouble(6), c.getInt(7),
                        ),
                    )
                }
            }
        }
    }

    @get:JvmSynthetic internal val checkStorage get() = store
    @JvmSynthetic internal fun presentForCheck(db: SQLiteDatabase) = !missingWallet(db)

    internal suspend fun historyPosition(): Long? {
        val local = meta(LogScanner.META_LOGS_CURSOR)?.toLongOrNull()
        return BatchHistory.current(local, null)
    }

    @JvmSynthetic internal suspend fun advanceHistory(move: BatchHistory.Move): Long? {
        check(move.id == walletId)
        move.skipped?.let { noteUnreadBlocks(it.first, it.last) }
        if (move.write) store.moveHistory(move, this, checkWalletExists)
        return move.consume(walletId)
    }

    private fun gapValue(db: SQLiteDatabase, key: String): Long? =
        db.rawQuery("SELECT value FROM wallet_meta WHERE $w AND key=?", arrayOf(key)).use {
            if (it.moveToFirst()) it.getString(0).toLongOrNull() else null
        }

    private fun gap(db: SQLiteDatabase): LongRange? {
        val from = gapValue(db, META_UNREAD_FROM) ?: return null
        val to = gapValue(db, META_UNREAD_TO) ?: return null
        return (from..to).takeUnless { it.isEmpty() }
    }

    private fun resetGap(db: SQLiteDatabase) {
        for (key in listOf(META_GAP_LOGS_OK, META_GAP_BS_OK, META_GAP_BS_FROM, META_GAP_BS_FAILS))
            db.delete("wallet_meta", "$w AND key=?", arrayOf(key))
    }

    suspend fun noteUnreadBlocks(from: Long, to: Long) {
        if (to < from) return
        store.write(setOf(Table.WALLET_META), walletId) { db ->
            if (removed) return@write
            val old = gap(db)
            val low = minOf(from, old?.first ?: from, gapValue(db, META_GAP_BS_FROM) ?: from)
            val high = maxOf(to, old?.last ?: to)
            resetGap(db)
            putMetaIn(db, META_UNREAD_FROM, low.toString())
            putMetaIn(db, META_UNREAD_TO, high.toString())
            putMetaIn(db, META_GAP_BS_FROM, low.toString())
            check(gap(db) == low..high)
        }
    }

    suspend fun gapBlockscoutFrom(): Long? = meta(META_GAP_BS_FROM)?.toLongOrNull()

    suspend fun gapBlockscoutFails(): Int = meta(META_GAP_BS_FAILS)?.toIntOrNull() ?: 0

    suspend fun noteBlockscoutPass(failed: Boolean) =
        if (failed) putMeta(META_GAP_BS_FAILS, (gapBlockscoutFails() + 1).toString())
        else if (meta(META_GAP_BS_FAILS) != null) deleteMeta(META_GAP_BS_FAILS) else Unit

    internal suspend fun markGapBlockscoutRead(expected: LongRange) =
        store.write(setOf(Table.WALLET_META), walletId) { db ->
            if (!removed && gap(db) == expected) putMetaIn(db, META_GAP_BS_OK, "1")
        }

    suspend fun gapLogsRead(): Boolean = meta(META_GAP_LOGS_OK) == "1"

    suspend fun gapBlockscoutRead(): Boolean = meta(META_GAP_BS_OK) == "1"

    suspend fun unreadBlocks(): LongRange? = store.read(::gap)

    internal suspend fun coveredWindow(expected: LongRange, start: Long) =
        store.write(setOf(Table.WALLET_META), walletId) { db ->
            check(!removed && gap(db) == expected && start in expected)
            if (start == expected.first) putMetaIn(db, META_GAP_LOGS_OK, "1")
            else putMetaIn(db, META_UNREAD_TO, (start - 1).toString())
        }

    internal suspend fun closeCoveredGap(atMs: Long) = closeGap(atMs)

    private suspend fun closeGap(atMs: Long) =
        store.write(setOf(Table.WALLET_META, Table.TX), walletId) { db ->
            if (removed || gap(db) == null) return@write false
            if (!BatchHistory.closed(gapValue(db, META_GAP_LOGS_OK) == 1L,
                    gapValue(db, META_GAP_BS_OK) == 1L)) return@write false
            for (key in listOf(META_UNREAD_FROM, META_UNREAD_TO)) db.delete("wallet_meta", "$w AND key=?", arrayOf(key))
            resetGap(db)
            val stamp = HistoryBackfill.META_CAUGHT_AT
            putMetaIn(db, stamp, atMs.toString())
            check(gapValue(db, stamp) == atMs)
            db.execSQL("UPDATE tx SET staged_below = NULL WHERE $w AND staged_below IS NOT NULL")
            true
        }

    suspend fun releaseStaged() = store.write(setOf(Table.TX), walletId) { db ->
        if (removed) return@write
        db.execSQL("UPDATE tx SET staged_below = NULL WHERE $w AND staged_below IS NOT NULL")
    }

    suspend fun oldestStoredBlock(): Long? = store.read { db ->
        db.rawQuery("SELECT MIN(block) FROM tx WHERE $w AND block IS NOT NULL", null)
            .use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
    }

    suspend fun stagedCount(): Int = store.read { db ->
        db.rawQuery("SELECT COUNT(*) FROM tx WHERE $w AND staged_below IS NOT NULL", null)
            .use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    private fun requireOrdinaryKey(key: String) {
        require(key != LogScanner.META_LOGS_CURSOR)
        require(key != CheckedStore.META_CHECKED)
        require(!key.startsWith(TronProtocol.META_PREFIX) && !key.startsWith(TRON_PLAN_PREFIX))
    }

    suspend fun putMeta(key: String, value: String) {
        requireOrdinaryKey(key)
        if (perWallet(key)) store.write(setOf(Table.WALLET_META), walletId) { db -> putMetaIn(db, key, value) }
        else store.write(setOf(Table.META)) { db -> putMetaIn(db, key, value) }
    }

    @JvmSynthetic internal suspend fun finishStream(
        net: EthNetwork, stream: String, expected: String, at: Long,
    ) {
        val keys = HistoryStreams
        val all = keys.of(net).map { keys.catchKey(it.first) }
        val key = keys.catchKey(stream)
        require(key in all)
        store.write(setOf(Table.WALLET_META), walletId) { db ->
            if (removed) return@write
            if (db.delete("wallet_meta", "$w AND key=? AND value=?", arrayOf(key, expected)) != 1) return@write
            val pending = all.any { current ->
                db.rawQuery("SELECT 1 FROM wallet_meta WHERE $w AND key=?", arrayOf(current)).use { it.moveToFirst() }
            }
            if (!pending && gap(db) == null) {
                val stamp = HistoryBackfill.META_CAUGHT_AT
                putMetaIn(db, stamp, at.toString())
                check(gapValue(db, stamp) == at)
            }
        }
    }

    suspend fun deleteMeta(key: String) {
        requireOrdinaryKey(key)
        require(perWallet(key)) { "only per-wallet keys" }
        store.write(setOf(Table.WALLET_META), walletId) { db ->
            if (removed) return@write
            db.delete("wallet_meta", "$w AND key = ?", arrayOf(key))
        }
    }

    suspend fun hasRows(hash: String): Boolean = store.read { db ->
        db.rawQuery("SELECT 1 FROM tx WHERE $w AND hash = ? LIMIT 1", arrayOf(hash)).use { it.moveToFirst() }
    }

    suspend fun metaPrefixed(prefix: String): Map<String, String> {
        require(prefix.isNotEmpty() && perWallet(prefix)) { "only per-wallet keys" }
        return store.read { db ->
            val out = LinkedHashMap<String, String>()
            db.rawQuery("SELECT key, value FROM wallet_meta WHERE $w AND substr(key, 1, ${prefix.length}) = ?", arrayOf(prefix))
                .use { c -> while (c.moveToNext()) out[c.getString(0)] = c.getString(1) }
            out
        }
    }

    suspend fun historyFirst(net: EthNetwork) = store.read { db -> readHistoryFirst(db, net) }

    private fun readHistoryFirst(db: SQLiteDatabase, net: EthNetwork): HistoryFirstState {
        val meta = HashMap<String, String>()
        db.rawQuery("SELECT key, value FROM wallet_meta WHERE $w AND key LIKE 'hist!_%' ESCAPE '!'", null).use { c -> while (c.moveToNext()) meta[c.getString(0)] = c.getString(1) }
        val finished = HashSet<String>()
        db.rawQuery("SELECT stream FROM history_progress WHERE $w AND source <> '${LogBackfill.SOURCE}' AND done = 1", null).use { c -> while (c.moveToNext()) finished += c.getString(0) }
        return HistoryStreams.state(
            net, complete = meta["hist_complete"] == "1", meta = meta, finished = finished, retryAtMs = meta["hist_retry_at"]?.toLongOrNull(),
        )
    }

    private fun putMetaIn(db: SQLiteDatabase, key: String, value: String) {
        if (perWallet(key)) {
            if (missingWallet(db)) return
            db.insertWithOnConflict(
                "wallet_meta", null,
                ContentValues().apply {
                    put("wallet_id", walletId)
                    put("address", address)
                    put("key", key)
                    put("value", value)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        } else {
            db.insertWithOnConflict("meta", null, ContentValues().apply { put("key", key); put("value", value) }, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    suspend fun meta(key: String): String? = store.read { db ->
        if (perWallet(key)) {
            db.rawQuery("SELECT value FROM wallet_meta WHERE $w AND key = ?", arrayOf(key)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } else {
            db.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(key)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }
    }

    suspend fun saveBtcSync(rows: List<TxRow>, spendableSat: Long, receivingSat: Long, nowMs: Long, turn: CommitTurn? = null) {
        store.write(setOf(Table.TX, Table.BALANCE, Table.WALLET_META), walletId, null, turn) { db ->
            if (removed) return@write Saved(Disposition.RETIRED, null)
            if (db.rawQuery("SELECT 1 FROM wallets WHERE id = $walletId", null).use { !it.moveToFirst() }) return@write Saved(Disposition.RETIRED, null)
            for (row in rows) {
                if (SpamRules.dropAtWrite(row)) continue
                db.delete("tx", "$w AND hash = ? AND direction <> ? AND raw IS NULL", arrayOf(row.hash, row.direction.name))
                val id = db.insertWithOnConflict("tx", null, row.toValues(), SQLiteDatabase.CONFLICT_IGNORE)
                if (id == -1L) {
                    db.update(
                        "tx",
                        ContentValues().apply {
                            put("status", row.status.name)
                            put("block", row.block)
                            put("block_time", row.blockTime)
                            if (row.counterparty != null) put("counterparty", row.counterparty)
                            put("amount", row.amount.toString())
                            if (row.fee != null) put("fee", row.fee.toString())
                            put("updated_at", row.updatedAt)
                        },
                        "$w AND hash = ? AND log_index = -1", arrayOf(row.hash),
                    )
                }
            }
            db.insertWithOnConflict(
                "balance", null,
                ContentValues().apply {
                    put("wallet_id", walletId)
                    put("address", address)
                    put("asset", AssetId.BTC.name)
                    put("units", spendableSat.toString())
                    putNull("block")
                    put("read_at", nowMs)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            db.insertWithOnConflict(
                "wallet_meta", null,
                ContentValues().apply {
                    put("wallet_id", walletId)
                    put("address", address)
                    put("key", META_BTC_RECEIVING)
                    put("value", receivingSat.toString())
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            Saved(Disposition.WRITTEN, null)
        }
    }

    suspend fun btcPendingUnsigned(): List<String> = store.read { db ->
        db.rawQuery("SELECT DISTINCT hash FROM tx WHERE $w AND asset = 'BTC' AND status = 'PENDING' AND raw IS NULL", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
    }

    suspend fun removeBtcPending(hashes: Collection<String>) = store.write(setOf(Table.TX), walletId) { db ->
        if (removed) return@write
        for (h in hashes) db.delete("tx", "$w AND asset = 'BTC' AND hash = ? AND status = 'PENDING' AND raw IS NULL", arrayOf(h))
    }

    suspend fun insertBtcSigned(row: TxRow) = store.write(setOf(Table.TX), walletId) { db ->
        if (removed) return@write
        db.insertWithOnConflict("tx", null, row.toValues(), SQLiteDatabase.CONFLICT_IGNORE)
    }

    suspend fun insertSignedWithPlan(row: TxRow, prefix: String, plan: String) {
        requireOrdinaryKey(prefix + row.hash)
        insertWithPlan(row, prefix, plan)
    }

    internal suspend fun storeReview(review: TronSendAdapter.SignedReview, now: Long) {
        val plan = review.plan
        check(review.account === this && plan.walletId == walletId && plan.from == address)
        val signed = review.signed
        val row = TxRow(hash = signed.id, direction = Direction.OUT, asset = plan.asset,
            counterparty = plan.to, amount = plan.amount, status = TxStatus.SIGNED, raw = signed.raw.copyOf(),
            fee = plan.fee, createdAt = now, updatedAt = now)
        insertWithPlan(row, TRON_PLAN_PREFIX, review.encodedPlan)
    }

    private suspend fun insertWithPlan(row: TxRow, prefix: String, plan: String) = store.write(setOf(Table.TX, Table.WALLET_META), walletId) { db ->
        check(currentTronKey(db)) { "retired signing account" }
        if (missingWallet(db)) return@write
        db.insertWithOnConflict("tx", null, row.toValues(), SQLiteDatabase.CONFLICT_IGNORE)
        putMetaIn(db, prefix + row.hash, plan)
        if (prefix == TRON_PLAN_PREFIX) {
            db.rawQuery("""SELECT t.raw, m.value FROM tx t JOIN wallet_meta m
                ON m.wallet_id = t.wallet_id AND m.address = t.address AND m.key = ?
                WHERE t.wallet_id = ? AND t.address = ? AND t.hash = ? AND t.log_index = -1
                AND t.direction = 'OUT' AND t.asset = ?""",
                arrayOf(prefix + row.hash, walletId.toString(), address, row.hash, row.asset.name)).use { c ->
                check(c.moveToFirst() && c.getBlob(0).contentEquals(row.raw) && c.getString(1) == plan)
            }
        }
    }

    suspend fun setOwnStatus(hash: String, status: TxStatus, error: String?, nowMs: Long, onlyFrom: Set<TxStatus>? = null): Boolean = store.write(setOf(Table.TX), walletId) { db ->
        if (removed) return@write false
        val guard = (onlyFrom?.joinToString(",", " AND status IN (", ")") { "'${it.name}'" } ?: "") +
            if (status == TxStatus.EXPIRED) " AND asset NOT IN $TRON_ASSETS" else ""
        db.update(
            "tx",
            ContentValues().apply {
                put("status", status.name)
                put("error", error)
                put("updated_at", nowMs)
            },
            "$w AND hash = ? AND log_index = -1$guard", arrayOf(hash),
        ) > 0
    }

    internal suspend fun applyTronExpiry(expiry: TronProviders.Expiry, nowMs: Long) = store.write(setOf(Table.TX), walletId) { db ->
        if (removed || !currentTronKey(db) || !expiry.consume(this)) return@write false
        val send = expiry.send
        val hash = expiry.txid
        val allowed = TxMoves.EXPIRE_FROM.joinToString(",") { "'${it.name}'" }
        val row = "$w AND hash = ? AND log_index = -1 AND asset IN $TRON_ASSETS AND status IN ($allowed)"
        val matches = db.rawQuery("SELECT raw FROM tx WHERE $row", arrayOf(hash)).use {
            it.moveToFirst() && !it.isNull(0) && it.getBlob(0).contentEquals(send.checked.raw)
        }
        if (!matches) return@write false
        val values = ContentValues().apply {
            put("status", TxStatus.EXPIRED.name)
            put("error", "expired at solidified block ${expiry.finalHeight}")
            put("updated_at", nowMs)
        }
        db.update("tx", values, "$row AND EXISTS (SELECT 1 FROM wallet_meta WHERE $w AND key = ? AND value = ?)",
            arrayOf(hash, TRON_PLAN_PREFIX + hash, send.plan)) > 0
    }

    suspend fun setOwnIncluded(hash: String, status: TxStatus, block: Long, blockTime: Long?, fee: BigInteger, error: String?, nowMs: Long): Boolean =
        store.write(setOf(Table.TX), walletId) { db ->
            if (removed || status == TxStatus.EXPIRED) return@write false
            db.update(
                "tx",
                ContentValues().apply {
                    put("status", status.name)
                    put("block", block)
                    if (blockTime != null) put("block_time", blockTime)
                    put("fee", fee.toString())
                    put("error", error)
                    put("updated_at", nowMs)
                },
                "$w AND hash = ? AND log_index = -1 AND direction = 'OUT' AND raw IS NOT NULL", arrayOf(hash),
            ) > 0
        }

    internal suspend fun mergeTransfers(pages: List<TronSync.Transfers>) {
        saveTronHistory(pages.flatMap { it.rows })
        removeTronOrphans(pages)
    }

    private suspend fun removeTronOrphans(pages: List<TronSync.Transfers>) {
        val read = pages.filter { it.solidMs != null && it.coversMs != null }
        if (read.isEmpty()) return
        store.write(setOf(Table.TX), walletId) { db ->
            if (removed || !currentTronKey(db)) return@write
            for (p in read) {
                val covers = p.coversMs!!
                val listed = p.rows.map { it.hash }.toSet() + p.skippedTxids
                val orphans = db.rawQuery(
                    "SELECT hash FROM tx WHERE $w AND asset = ? AND status = 'PENDING' AND raw IS NULL AND log_index = ? AND block_time > ? AND block_time < ? AND block_time <= ?",
                    arrayOf(p.asset.name, TronSync.HISTORY_LOG_INDEX.toString(), covers.first.toString(), covers.last.toString(), p.solidMs!!.toString()),
                ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }.filter { it !in listed }
                for (h in orphans) db.delete("tx", "$w AND asset = ? AND hash = ? AND status = 'PENDING' AND raw IS NULL", arrayOf(p.asset.name, h))
            }
        }
    }

    internal suspend fun applyPage(delta: HistoryDelta<WalletRepository, TronSync.Transfers>) {
        val order = kotlin.coroutines.coroutineContext[ReadOrder]
        delta.reserve(this, order, address)
        val saved = mergeTron(delta.rows.rows, null, page = delta)
        if (saved == TronSave.RETIRED) throw kotlinx.coroutines.CancellationException("retired history page")
        store.write(setOf(Table.WALLET_META), walletId) { db ->
            val key = delta.page.key
            require(key == TronProtocol.pageKey(TronProtocol.NATIVE_STREAM) || key == TronProtocol.pageKey(TronProtocol.TOKEN_STREAM))
            check(!removed && currentTronKey(db))
            fun cursor() = db.rawQuery("SELECT value FROM wallet_meta WHERE $w AND key = ?", arrayOf(key)).use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            delta.consume(this, order, address, cursor(), store.committedRevision)
            val next = TronProtocol.nextFingerprint(delta.next)
            putMetaIn(db, key, next)
            check(cursor() == next)
        }
    }

    private suspend fun saveTronHistory(rows: List<TxRow>) {
        mergeTron(rows, null)
    }

    internal class BalanceCommit private constructor(
        val turn: CommitTurn, val status: TronSave, val predecessor: Long?, val revision: Long,
    ) {
        companion object {
            suspend fun run(write: TronProviders.Balance, turn: CommitTurn): BalanceCommit {
                check(turn.observation === write)
                val repo = write.repo
                val pending = Pending(turn)
                val status = repo.mergeTron(emptyList(), write, pending)
                return BalanceCommit(turn, status, pending.predecessor, repo.store.committedRevision)
            }
        }
    }

    private class Pending(val turn: CommitTurn) {
        var predecessor: Long? = null
    }

    internal enum class TronSave { WRITTEN, RETIRED, NEAR, MATCHED_ROLLBACK }

    private fun currentTronKey(db: SQLiteDatabase): Boolean {
        val index = tronIndex ?: return true
        return db.rawQuery("""SELECT 1 FROM wallets w JOIN account_key k ON k.group_id = w.group_id
            AND k.account_index = w.account_index WHERE w.id = $walletId AND k.account_index = $index
            AND k.chain = 'TRON' AND k.address = ?""", arrayOf(address)).use { it.moveToFirst() }
    }

    internal suspend fun resolveTron(head: TronProviders.Evidence) = store.read { resolveTron(it, head) }

    private fun resolveTron(db: SQLiteDatabase, head: TronProviders.Evidence, pending: Pending? = null): TronSave {
        val previous = db.rawQuery(
            "SELECT block, read_at FROM balance WHERE $w AND asset IN $TRON_ASSETS AND block IS NOT NULL ORDER BY block DESC, read_at DESC LIMIT 1", null,
        ).use { if (it.moveToFirst()) it.getLong(0) to it.getLong(1) else null }
        pending?.predecessor = previous?.first
        return head.resolve(previous?.first, previous?.second) {
            db.rawQuery("SELECT value FROM wallet_meta WHERE $w AND key = ?", arrayOf(META_TRON_HEAD)).use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }
    }

    private class BalanceEffect(
        val status: TronSave, override val predecessor: Long?,
        override val history: HistoryDelta<*, *>? = null,
    ) : SQLiteWriter.Effect {
        override val disposition = when (status) {
            TronSave.WRITTEN, TronSave.MATCHED_ROLLBACK -> Disposition.WRITTEN
            TronSave.NEAR -> Disposition.RETAINED
            TronSave.RETIRED -> Disposition.RETIRED
        }
    }

    private suspend fun mergeTron(rows: List<TxRow>, write: TronProviders.Balance?, pending: Pending? = null,
        page: HistoryDelta<WalletRepository, TronSync.Transfers>? = null,
    ): TronSave {
        val balances = write?.rows().orEmpty()
        val head = write?.evidence
        return store.write(setOf(Table.TX, Table.BALANCE), walletId, head?.let { it::requireLatest }, pending?.turn) { db ->
            if (removed || !currentTronKey(db)) return@write BalanceEffect(TronSave.RETIRED, null)
            if (db.rawQuery("SELECT 1 FROM wallets WHERE id = $walletId", null).use { !it.moveToFirst() }) return@write BalanceEffect(TronSave.RETIRED, null)
            var result = TronSave.WRITTEN
            if (head != null) {
                result = resolveTron(db, head, pending)
                if (result == TronSave.NEAR) return@write BalanceEffect(result, pending?.predecessor)
                putMetaIn(db, META_TRON_HEAD, "${head.number}:${head.timestampMs}")
            }
            if (db.rawQuery("SELECT 1 FROM wallet_meta WHERE $w AND key = ?", arrayOf(META_TRON_ZERO_SWEPT)).use { !it.moveToFirst() }) {
                db.delete("tx", "$w AND asset IN $TRON_ASSETS AND amount = '0' AND raw IS NULL", null)
                putMetaIn(db, META_TRON_ZERO_SWEPT, "1")
            }
            for (row in rows) {
                val signed = db.rawQuery(
                    "SELECT raw IS NOT NULL FROM tx WHERE $w AND hash = ? AND log_index = -1 AND direction = ? AND asset = ?", arrayOf(row.hash, row.direction.name, row.asset.name),
                ).use { c -> if (c.moveToFirst()) c.getInt(0) == 1 else null }
                val at = if (signed == true) -1L else row.logIndex
                if (signed == false && row.logIndex != -1L) {
                    db.updateWithOnConflict(
                        "tx", ContentValues().apply { put("log_index", row.logIndex) },
                        "$w AND hash = ? AND log_index = -1 AND direction = ? AND asset = ? AND raw IS NULL", arrayOf(row.hash, row.direction.name, row.asset.name), SQLiteDatabase.CONFLICT_IGNORE,
                    )
                }
                if (signed != true && SpamRules.dropAtWrite(row)) continue
                if (signed != true && db.insertWithOnConflict("tx", null, row.toValues(), SQLiteDatabase.CONFLICT_IGNORE) != -1L) continue
                val key = arrayOf(row.hash, at.toString(), row.direction.name, row.asset.name)
                if (signed != true && row.status != TxStatus.PENDING) {
                    db.update(
                        "tx",
                        ContentValues().apply {
                            put("status", row.status.name)
                            put("block", row.block)
                            put("block_time", row.blockTime)
                            put("updated_at", row.updatedAt)
                        },
                        "$w AND hash = ? AND log_index = ? AND direction = ? AND asset = ? AND status = 'PENDING' AND raw IS NULL", key,
                    )
                }
                row.fee?.let { fee -> db.update("tx", ContentValues().apply { put("fee", fee.toString()) }, "$w AND hash = ? AND log_index = ? AND direction = ? AND asset = ? AND fee IS NULL", key) }
            }
            for (r in balances) {
                db.insertWithOnConflict(
                    "balance", null,
                    ContentValues().apply {
                        put("wallet_id", walletId)
                        put("address", address)
                        put("asset", r.asset.name)
                        put("units", r.units.toString())
                        put("block", r.block)
                        put("read_at", r.readAt)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            if (head != null) requireBalanceProjection(db, balances, "${head.number}:${head.timestampMs}")
            BalanceEffect(result, pending?.predecessor, page)
        }.status
    }

    private fun requireBalanceProjection(db: SQLiteDatabase, rows: List<BalanceRow>, head: String) {
        val expected = rows.associateBy { it.asset.name }
        check(expected.keys == setOf(AssetId.TRX.name, AssetId.USDT_TRON.name))
        db.rawQuery("SELECT asset, units, block, read_at FROM balance WHERE $w AND asset IN $TRON_ASSETS", null).use { c ->
            check(c.count == expected.size)
            while (c.moveToNext()) {
                val row = expected.getValue(c.getString(0))
                check(c.getString(1) == row.units.toString() && c.longOrNull(2) == row.block && c.getLong(3) == row.readAt)
            }
        }
        db.rawQuery("SELECT value FROM wallet_meta WHERE $w AND key = ?", arrayOf(META_TRON_HEAD)).use { c ->
            check(c.moveToFirst() && c.getString(0) == head)
        }
    }

    fun observeBtcReceiving(): Flow<Long> = store.observe(setOf(Table.WALLET_META), walletId) { db ->
        db.rawQuery("SELECT value FROM wallet_meta WHERE $w AND key = ?", arrayOf(META_BTC_RECEIVING)).use { c -> if (c.moveToFirst()) c.getString(0).toLongOrNull() ?: 0L else 0L }
    }

    private fun TxRow.toValues() = ContentValues().apply {
        put("hash", hash)
        put("log_index", logIndex)
        put("direction", direction.name)
        put("asset", asset.name)
        put("counterparty", counterparty)
        put("amount", amount.toString())
        put("status", status.name)
        put("nonce", nonce)
        put("raw", raw)
        put("max_fee", maxFee?.toString())
        put("max_priority", maxPriority?.toString())
        put("gas_limit", gasLimit)
        put("block", block)
        put("block_hash", blockHash)
        put("fee", fee?.toString())
        put("error", error)
        put("replaced_by", replacedBy)
        put("created_at", createdAt)
        put("updated_at", updatedAt)
        put("block_time", blockTime)
        put("pending_fee_estimate", pendingFeeEstimate?.toString())
        put("staged_below", stagedBelow)
        put("tx_sender", txSender)
        put("wallet_id", walletId)
        put("address", address)
    }

    private fun Cursor.rows(): List<TxRow> {
        val out = ArrayList<TxRow>()
        val ix = { name: String -> getColumnIndexOrThrow(name) }
        while (moveToNext()) {
            val asset = AssetId.stored(getString(ix("asset"))) ?: continue
            val direction = storedEnum<Direction>(getString(ix("direction"))) ?: continue
            val status = storedEnum<TxStatus>(getString(ix("status"))) ?: continue
            out += TxRow(
                id = getLong(ix("id")),
                hash = getString(ix("hash")),
                logIndex = getLong(ix("log_index")),
                direction = direction,
                asset = asset,
                counterparty = getString(ix("counterparty")),
                amount = BigInteger(getString(ix("amount"))),
                status = status,
                nonce = longOrNull(ix("nonce")),
                raw = if (isNull(ix("raw"))) null else getBlob(ix("raw")),
                maxFee = stringOrNull(ix("max_fee"))?.let(::BigInteger),
                maxPriority = stringOrNull(ix("max_priority"))?.let(::BigInteger),
                gasLimit = longOrNull(ix("gas_limit")),
                block = longOrNull(ix("block")),
                blockHash = stringOrNull(ix("block_hash")),
                fee = stringOrNull(ix("fee"))?.let(::BigInteger),
                error = stringOrNull(ix("error")),
                replacedBy = stringOrNull(ix("replaced_by")),
                createdAt = getLong(ix("created_at")),
                updatedAt = getLong(ix("updated_at")),
                blockTime = longOrNull(ix("block_time")),
                pendingFeeEstimate = stringOrNull(ix("pending_fee_estimate"))?.let(::BigInteger),
                unknownChecks = getInt(ix("unknown_checks")),
                unknownMs = getLong(ix("unknown_ms")),
                unknownAt = longOrNull(ix("unknown_at")),
                stagedBelow = longOrNull(ix("staged_below")),
                txSender = stringOrNull(ix("tx_sender")),
            )
        }
        return out
    }
}

private fun Cursor.longOrNull(i: Int): Long? = if (isNull(i)) null else getLong(i)
private fun Cursor.stringOrNull(i: Int): String? = if (isNull(i)) null else getString(i)
