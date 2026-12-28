package app.flickwallet.data.store

import app.flickwallet.data.rpc.Clock
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.math.BigInteger
import kotlinx.coroutines.flow.Flow
import app.flickwallet.data.model.AssetId

import app.flickwallet.data.btc.BtcScanState
data class WalletEntry(
    val id: Long,
    val name: String,
    val address: String?,
    val accountIndex: Int?,
    val phraseId: String?,
    val position: Long,
    val btcXpub: String? = null,
    val btcAddress: String? = null,
    val groupId: Long? = null,
    val hidden: Boolean = false,
    val keyMismatch: Boolean = false,
    val groupPosition: Long? = null,
)

data class WalletTotals(val balances: Map<AssetId, BalanceRow>, val inFlight: List<TxRow>)

class Wallets(private val store: Store) {

    suspend fun list(): List<WalletEntry> = store.read(::readList)

    suspend fun listAt(): Pair<Long, List<WalletEntry>> = store.read(::readListAt)

    fun observeAt(): Flow<Pair<Long, List<WalletEntry>>> = store.observe(setOf(Table.WALLET), ::readListAt)

    private fun readListAt(db: SQLiteDatabase): Pair<Long, List<WalletEntry>> = store.writeCount to readList(db)

    private fun readList(db: SQLiteDatabase): List<WalletEntry> {
        val all = readAll(db)
        val pending = pendingOf(db, all).map { it.id }.toSet()
        return all.filter { it.address != null && it.id !in pending }
    }

    suspend fun all(): List<WalletEntry> = store.read(::readAll)

    private fun readAll(db: SQLiteDatabase): List<WalletEntry> =
        db.rawQuery(
            "SELECT w.id, w.name, w.address, w.account_index, w.phrase_id, w.position, w.btc_xpub, w.btc_address, w.group_id, w.hidden, w.key_mismatch, g.position " +
                "FROM wallets w LEFT JOIN wallet_group g ON g.id = w.group_id ORDER BY w.position, w.id",
            null,
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        WalletEntry(
                            id = c.getLong(0),
                            name = if (c.isNull(1)) WalletRules.defaultAccountName(if (c.isNull(3)) null else c.getInt(3)) else c.getString(1),
                            address = if (c.isNull(2)) null else c.getString(2),
                            accountIndex = if (c.isNull(3)) null else c.getInt(3),
                            phraseId = if (c.isNull(4)) null else c.getString(4),
                            position = if (c.isNull(5)) c.getLong(0) else c.getLong(5),
                            btcXpub = if (c.isNull(6)) null else c.getString(6),
                            btcAddress = if (c.isNull(7)) null else c.getString(7),
                            groupId = if (c.isNull(8)) null else c.getLong(8),
                            hidden = c.getInt(9) != 0,
                            keyMismatch = c.getInt(10) != 0,
                            groupPosition = if (c.isNull(11)) null else c.getLong(11),
                        ),
                    )
                }
            }
        }

    suspend fun nextId(): Long = store.write(setOf(Table.META)) { db ->
        val counter = db.rawQuery("SELECT value FROM meta WHERE key = '$NEXT_ID'", null).use { c -> if (c.moveToFirst()) c.getString(0).toLongOrNull() else null } ?: 1L
        val past = db.rawQuery("SELECT MAX(id) FROM wallets", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) + 1 else 1L }
        val id = maxOf(counter, past)
        setCounter(db, id + 1)
        id
    }

    suspend fun claimFirst() = store.write(setOf(Table.META)) { db ->
        val counter = db.rawQuery("SELECT value FROM meta WHERE key = '$NEXT_ID'", null).use { c -> if (c.moveToFirst()) c.getString(0).toLongOrNull() else null } ?: 1L
        if (counter < 2) setCounter(db, 2)
    }

    suspend fun recoverFromVaults(vaultIds: Collection<Long>, snapshots: Map<Long, Pair<String, String>>): List<Long> {
        if (vaultIds.isEmpty()) return emptyList()
        val present = store.read { db ->
            db.rawQuery("SELECT id FROM wallets UNION SELECT id FROM vault", null).use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }
        }
        if (vaultIds.all { it <= 0 || it in present }) return emptyList()
        return store.write(setOf(Table.WALLET, Table.META)) { db ->
            val have = db.rawQuery("SELECT id FROM wallets UNION SELECT id FROM vault", null).use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }
            val missing = vaultIds.filter { it > 0 && it !in have }.distinct().sorted()
            if (missing.isEmpty()) return@write emptyList()
            val taken = db.rawQuery("SELECT address FROM wallets WHERE address IS NOT NULL", null)
                .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0).lowercase()) }.toMutableSet() }
            val now = Clock.System.nowMs()
            for (id in missing) {
                val snap = snapshots[id]
                val address = snap?.second?.takeIf { it.startsWith("0x") && it.length == 42 && it.lowercase() !in taken }
                address?.let { taken += it.lowercase() }
                db.insertOrThrow(
                    "wallets", null,
                    ContentValues().apply {
                        put("id", id)
                        put("name", snap?.first?.trim()?.takeIf { it.isNotEmpty() } ?: "Wallet $id")
                        if (address != null) put("address", address) else putNull("address")
                        putNull("account_index")
                        put("position", id)
                        put("created_at", now)
                    },
                )
            }
            setRecovered(db, readRecovered(db) + missing)
            val past = (missing + have).max() + 1
            val counter = db.rawQuery("SELECT value FROM meta WHERE key = '$NEXT_ID'", null).use { c -> if (c.moveToFirst()) c.getString(0).toLongOrNull() else null } ?: 1L
            if (counter < past) setCounter(db, past)
            missing
        }
    }

    suspend fun recoveredIds(): Set<Long> = store.read(::readRecovered)

    suspend fun pendingRecovery(): List<WalletEntry> = store.read { db -> pendingOf(db, readAll(db)) }.sortedBy { it.id }

    suspend fun restoreRecovered(id: Long, address: String, index: Int, phraseId: String): Boolean = store.write(setOf(Table.WALLET)) { db ->
        val clash = db.rawQuery("SELECT 1 FROM wallets WHERE id != ? AND address = ? COLLATE NOCASE", arrayOf(id.toString(), address)).use { it.moveToFirst() }
        db.update(
            "wallets",
            ContentValues().apply {
                if (clash) putNull("address") else put("address", address)
                put("account_index", index)
                put("phrase_id", phraseId)
            },
            "id = $id", null,
        )
        !clash
    }

    private fun readRecovered(db: SQLiteDatabase): Set<Long> =
        db.rawQuery("SELECT value FROM meta WHERE key = '$RECOVERED'", null).use { c -> if (c.moveToFirst()) c.getString(0) else null }
            ?.split(',')?.mapNotNull { it.trim().toLongOrNull() }?.toSet() ?: emptySet()

    private fun setRecovered(db: SQLiteDatabase, ids: Set<Long>) {
        if (ids.isEmpty()) db.delete("meta", "key = '$RECOVERED'", null)
        else db.insertWithOnConflict("meta", null, ContentValues().apply { put("key", RECOVERED); put("value", ids.sorted().joinToString(",")) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun pendingOf(db: SQLiteDatabase, rows: List<WalletEntry>): List<WalletEntry> {
        val recovered = readRecovered(db)
        return if (recovered.isEmpty()) emptyList() else rows.filter { it.id in recovered && it.accountIndex == null }
    }

    private fun setCounter(db: SQLiteDatabase, next: Long) =
        db.insertWithOnConflict("meta", null, ContentValues().apply { put("key", NEXT_ID); put("value", next.toString()) }, SQLiteDatabase.CONFLICT_REPLACE)

    internal companion object {
        private const val NEXT_ID = "next_wallet_id"
        private const val RECOVERED = "recovered_wallet_ids"

        val ROW_TABLES = setOf(Table.WALLET, Table.TX, Table.BALANCE, Table.HISTORY_PROGRESS, Table.WALLET_META, Table.PHRASE_SCAN, Table.ASSET_SORT, Table.BTC_SCAN, Table.NOTIFY)
    }

    suspend fun rename(id: Long, name: String) = store.write(setOf(Table.WALLET)) { db ->
        db.update("wallets", ContentValues().apply { put("name", name) }, "id = $id", null)
    }

    suspend fun setBtcKey(id: Long, xpub: String, address: String) = store.write(setOf(Table.WALLET)) { db ->
        db.update("wallets", ContentValues().apply { put("btc_xpub", xpub); put("btc_address", address) }, "id = $id", null)
    }

    suspend fun btcScan(id: Long): BtcScanState? = store.read { db ->
        db.rawQuery("SELECT version, used_change, next_change, full_scan_at, used_receive, probe_first FROM btc_scan WHERE wallet_id = $id", null).use { c ->
            if (!c.moveToFirst()) return@use null
            BtcScanState(
                version = c.getInt(0),
                usedReceive = c.getString(4).split(',').mapNotNull { it.toIntOrNull() }.toSet(),
                usedChange = c.getString(1).split(',').mapNotNull { it.toIntOrNull() }.toSet(),
                nextChange = c.getInt(2),
                fullScanAt = if (c.isNull(3)) null else c.getLong(3),
                probeFirst = c.getInt(5) != 0,
            )
        }
    }

    suspend fun saveBtcScan(id: Long, s: BtcScanState) = store.write(setOf(Table.BTC_SCAN)) { db ->
        if (db.rawQuery("SELECT 1 FROM wallets WHERE id = $id", null).use { !it.moveToFirst() }) return@write
        db.insertWithOnConflict(
            "btc_scan", null,
            ContentValues().apply {
                put("wallet_id", id)
                put("version", s.version)
                put("used_change", s.usedChange.sorted().joinToString(","))
                put("used_receive", s.usedReceive.sorted().joinToString(","))
                put("next_change", s.nextChange)
                put("full_scan_at", s.fullScanAt)
                put("probe_first", if (s.probeFirst) 1 else 0)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    suspend fun setPhraseId(id: Long, phraseId: String) = store.write(setOf(Table.WALLET)) { db ->
        db.update("wallets", ContentValues().apply { put("phrase_id", phraseId) }, "id = $id", null)
    }

    suspend fun saveScan(phraseId: String, funded: Collection<Int>) = store.write(setOf(Table.PHRASE_SCAN)) { db ->
        funded.forEach { i ->
            db.insertWithOnConflict(
                "phrase_scan", null,
                ContentValues().apply {
                    put("phrase_id", phraseId)
                    put("idx", i)
                },
                SQLiteDatabase.CONFLICT_IGNORE,
            )
        }
    }

    suspend fun funded(phraseId: String): Set<Int> = store.read { db ->
        db.rawQuery("SELECT idx FROM phrase_scan WHERE phrase_id = ?", arrayOf(phraseId)).use { c ->
            buildSet { while (c.moveToNext()) add(c.getInt(0)) }
        }
    }

    suspend fun removeRows(id: Long) = store.write(ROW_TABLES) { db -> deleteRows(db, id) }

    internal fun deleteRows(db: SQLiteDatabase, id: Long) {
        val phraseId = db.rawQuery("SELECT phrase_id FROM wallets WHERE id = $id", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
        listOf("tx", "balance", "history_progress", "wallet_meta", "asset_sort", "btc_scan", "notify_baseline", "notify_chain", "notified").forEach { db.delete(it, "wallet_id = $id", null) }
        db.delete("wallets", "id = $id", null)
        readRecovered(db).takeIf { id in it }?.let { setRecovered(db, it - id) }
        if (phraseId != null) {
            val others = db.rawQuery("SELECT COUNT(*) FROM wallets WHERE phrase_id = ?", arrayOf(phraseId)).use { c -> c.moveToFirst(); c.getInt(0) }
            if (others == 0) db.delete("phrase_scan", "phrase_id = ?", arrayOf(phraseId))
        }
    }

    suspend fun withOpenSends(): Set<Long> = store.read { db ->
        db.rawQuery(
            "SELECT DISTINCT wallet_id FROM tx WHERE asset <> 'BTC' AND (status = 'CONFIRMED' " +
                "OR (status IN ('SIGNED','PENDING','UNSEEN','SUPERSEDED','REJECTED') AND log_index = -1) " +
                "OR (status IN ('DROPPED','REPLACED') AND log_index = -1 AND nonce IS NOT NULL AND nonce >= COALESCE((" +
                "SELECT CAST(m.value AS INTEGER) FROM wallet_meta m WHERE m.wallet_id = tx.wallet_id AND m.address = tx.address " +
                "AND m.key = '${WalletRepository.META_DEAD_HORIZON}'), 0)))",
            null,
        ).use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }
    }

    fun observeTotals(): Flow<Map<Long, WalletTotals>> = store.observe(setOf(Table.BALANCE, Table.TX, Table.WALLET, Table.ACCOUNT_KEY), ::readTotals)

    suspend fun totals(): Map<Long, WalletTotals> = store.read(::readTotals)

    private fun readTotals(db: SQLiteDatabase): Map<Long, WalletTotals> {
        val balances = HashMap<Long, MutableMap<AssetId, BalanceRow>>()
        db.rawQuery(
            "SELECT b.wallet_id, b.asset, b.units, b.block, b.read_at FROM balance b JOIN wallets w ON w.id = b.wallet_id AND (w.address = b.address OR w.btc_address = b.address OR b.address IN (SELECT k.address FROM account_key k WHERE k.group_id = w.group_id AND k.account_index = w.account_index))",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val a = AssetId.stored(c.getString(1)) ?: continue
                balances.getOrPut(c.getLong(0)) { HashMap() }[a] = BalanceRow(a, BigInteger(c.getString(2)), if (c.isNull(3)) null else c.getLong(3), c.getLong(4))
            }
        }
        val flight = HashMap<Long, MutableList<TxRow>>()
        db.rawQuery(
            "SELECT t.wallet_id, t.hash, t.asset, t.amount, t.status, t.created_at FROM tx t JOIN wallets w ON w.id = t.wallet_id AND (w.address = t.address OR w.btc_address = t.address OR t.address IN (SELECT k.address FROM account_key k WHERE k.group_id = w.group_id AND k.account_index = w.account_index)) " +
                "WHERE t.log_index = -1 AND t.direction = 'OUT' AND t.status IN ('SIGNED','PENDING','UNSEEN')",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val asset = AssetId.stored(c.getString(2)) ?: continue
                val status = storedEnum<TxStatus>(c.getString(4)) ?: continue
                flight.getOrPut(c.getLong(0)) { ArrayList() } += TxRow(
                    hash = c.getString(1), direction = Direction.OUT, asset = asset, counterparty = null,
                    amount = BigInteger(c.getString(3)), status = status, createdAt = c.getLong(5), updatedAt = c.getLong(5),
                )
            }
        }
        return (balances.keys + flight.keys).associateWith { WalletTotals(balances[it] ?: emptyMap(), flight[it] ?: emptyList()) }
    }
}

object WalletRules {
    const val MAX_NAME = 24

    const val POOL_SIZE = 25

    fun poolIndexes(held: Set<Int>, funded: Set<Int>, size: Int): List<Int> {
        val taken = held.toMutableSet()
        return List(size.coerceAtLeast(0)) { nextAccountIndex(taken, funded).also { taken += it } }
    }

    fun poolAccountName(index: Int, existingInWallet: Collection<String>): String {
        val taken = existingInWallet.map { it.trim().lowercase() }.toSet()
        return generateSequence(index + 1) { it + 1 }.map { "Account $it" }.first { it.lowercase() !in taken }
    }

    fun defaultAccountName(accountIndex: Int?): String = "Account ${(accountIndex ?: 0) + 1}"

    private val WALLET_N = Regex("^Wallet (\\d+)$", RegexOption.IGNORE_CASE)

    fun nextWalletName(existing: Collection<String>): String {
        val max = existing.mapNotNull { name ->
            WALLET_N.matchEntire(name.trim())?.groupValues?.get(1)?.toBigIntegerOrNull()?.takeIf { it.signum() > 0 }
        }.maxOrNull() ?: java.math.BigInteger.ZERO
        val next = "Wallet ${max + java.math.BigInteger.ONE}"
        if (next.length <= MAX_NAME) return next
        val taken = existing.map { it.trim().lowercase() }.toSet()
        return generateSequence(1) { it + 1 }.map { "Wallet $it" }.first { it.lowercase() !in taken }
    }

    fun nextAccountIndex(held: Set<Int>, funded: Set<Int>): Int =
        funded.filter { it !in held }.minOrNull() ?: generateSequence(0) { it + 1 }.first { it !in held }

    fun accountName(phraseWalletName: String, index: Int, existing: Collection<String>): String {
        val base = "$phraseWalletName, account ${index + 1}".take(MAX_NAME).trim()
        val taken = existing.map { it.trim().lowercase() }.toSet()
        if (base.lowercase() !in taken) return base
        return generateSequence(2) { it + 1 }.map { n -> (base.take(MAX_NAME - " ($n)".length).trim() + " ($n)") }.first { it.lowercase() !in taken }
    }

    sealed interface NameCheck {
        data object Ok : NameCheck
        data object Empty : NameCheck
        data object TooLong : NameCheck
        data class Taken(val name: String) : NameCheck
    }

    fun checkName(input: String, others: Collection<String>): NameCheck {
        val t = input.trim()
        return when {
            t.isEmpty() -> NameCheck.Empty
            t.length > MAX_NAME -> NameCheck.TooLong
            others.any { it.trim().equals(t, ignoreCase = true) } -> NameCheck.Taken(others.first { it.trim().equals(t, ignoreCase = true) }.trim())
            else -> NameCheck.Ok
        }
    }

    fun typedNameMatches(typed: String, name: String): Boolean = typed.trim().equals(name.trim(), ignoreCase = true)

    fun ownWalletAt(address: String?, wallets: List<WalletEntry>): WalletEntry? {
        val a = address?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return wallets.firstOrNull { it.address.equals(a, ignoreCase = true) || it.btcAddress.equals(a, ignoreCase = true) }
    }
}
