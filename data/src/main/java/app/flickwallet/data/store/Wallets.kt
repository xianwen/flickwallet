package app.flickwallet.data.store

import app.flickwallet.data.rpc.Clock
import app.flickwallet.core.WalletNaming
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.math.BigInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import app.flickwallet.data.model.AssetId

import app.flickwallet.data.btc.BtcScanState
data class WalletEntry(
    val id: Long,
    val name: String,
    val address: String?,
    val accountIndex: Int?,
    val groupAddress: String?,
    val position: Long,
    val btcXpub: String? = null,
    val btcAddress: String? = null,
    val groupId: Long? = null,
    val hidden: Boolean = false,
    val keyMismatch: Boolean = false,
    val groupPosition: Long? = null,
    val nameN: Int? = null,
    val gen: Long = 0,
    val nameAuto: Boolean = false,
    val watch: Boolean = false,
    val target: WatchTarget? = null,
) {
    val saved: Boolean get() = address != null || watch

    val hasEth: Boolean get() = !address.isNullOrEmpty()

    val stored: WalletRules.StoredName get() = WalletRules.StoredName(name, nameN, nameAuto)

    val customName: Boolean get() = nameN == null && !nameAuto
}

data class WalletRows(val at: Long, val list: List<WalletEntry>, val groups: List<WalletGroup>, val gen: Long = 0)

data class WalletTotals(val balances: Map<AssetId, BalanceRow>, val inFlight: List<TxRow>)

class Wallets(private val store: Store) {

    suspend fun list(): List<WalletEntry> = store.read(::readList)

    suspend fun listAt(): WalletRows = store.read(::readListAt)

    val generation: Long get() = store.generation

    fun observeAt(): Flow<WalletRows> = store.observe(setOf(Table.WALLET, Table.WALLET_GROUP), ::readListAt)

    private fun readListAt(db: SQLiteDatabase): WalletRows = WalletRows(store.writeCount, readList(db), WalletGroups.readGroups(db), store.generation)

    private fun readList(db: SQLiteDatabase): List<WalletEntry> {
        val all = readAll(db)
        val pending = pendingOf(db, all).map { it.id }.toSet()
        return all.filter { it.saved && it.id !in pending }
    }

    suspend fun all(): List<WalletEntry> = store.read(::readAll)

    private fun readAll(db: SQLiteDatabase): List<WalletEntry> =
        db.rawQuery(
            "SELECT w.id, w.name, w.address, w.account_index, w.phrase_id, w.position, w.btc_xpub, w.btc_address, w.group_id, w.hidden, w.key_mismatch, g.position, w.name_n, w.name_auto, w.watch, t.chain, t.kind, t.value " +
                "FROM wallets w LEFT JOIN wallet_group g ON g.id = w.group_id " +
                "LEFT JOIN watch_target t ON w.watch = 1 AND t.group_id = w.group_id AND t.chain = (SELECT MIN(x.chain) FROM watch_target x WHERE x.group_id = w.group_id) " +
                "ORDER BY w.position, w.id",
            null,
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        WalletEntry(
                            id = c.getLong(0),
                            name = if (c.isNull(1)) WalletRules.defaultNumberedName(if (c.isNull(3)) null else c.getInt(3)) else c.getString(1),
                            address = if (c.isNull(2)) null else c.getString(2),
                            accountIndex = if (c.isNull(3)) null else c.getInt(3),
                            groupAddress = if (c.isNull(4)) null else c.getString(4),
                            position = if (c.isNull(5)) c.getLong(0) else c.getLong(5),
                            btcXpub = if (c.isNull(6)) null else c.getString(6),
                            btcAddress = if (c.isNull(7)) null else c.getString(7),
                            groupId = if (c.isNull(8)) null else c.getLong(8),
                            hidden = c.getInt(9) != 0,
                            keyMismatch = c.getInt(10) != 0,
                            groupPosition = if (c.isNull(11)) null else c.getLong(11),
                            nameN = WalletRules.accountN(if (c.isNull(1)) null else c.getString(1), if (c.isNull(12)) null else c.getInt(12), if (c.isNull(3)) null else c.getInt(3)),
                            gen = store.generation,
                            nameAuto = !c.isNull(1) && c.getInt(13) != 0,
                            watch = c.getInt(14) != 0,
                            target = if (c.isNull(15)) null else app.flickwallet.core.ChainKind.entries.firstOrNull { it.name == c.getString(15) }
                                ?.let { WatchTarget(it, c.getString(16) == WalletGroups.TARGET_ACCOUNT_KEY, c.getString(17)) },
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

    suspend fun recoverFromVaults(vaultIds: Collection<Long>, snapshots: Map<Long, Pair<String, String>>, generated: Map<Long, Int> = emptyMap()): List<Long> {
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
                        val n = generated[id]
                        if (n != null) {
                            put("name", WalletRules.generatedText(WalletRules.NameKind.ACCOUNT, n))
                            put("name_n", n)
                        } else {
                            put("name", snap?.first?.trim()?.takeIf { it.isNotEmpty() } ?: "Wallet $id")
                        }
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

    suspend fun restoreRecovered(id: Long, address: String, index: Int, groupAddress: String): Boolean = store.write(setOf(Table.WALLET)) { db ->
        val clash = db.rawQuery("SELECT 1 FROM wallets WHERE id != ? AND address = ? COLLATE NOCASE", arrayOf(id.toString(), address)).use { it.moveToFirst() }
        db.update(
            "wallets",
            ContentValues().apply {
                if (clash) putNull("address") else put("address", address)
                put("account_index", index)
                put("phrase_id", groupAddress)
            },
            "id = $id", null,
        )
        !clash
    }

    internal fun readRecovered(db: SQLiteDatabase): Set<Long> =
        strictIds(db.rawQuery("SELECT value FROM meta WHERE key = '$RECOVERED'", null).use { c -> if (c.moveToFirst()) c.getString(0) else null })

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

        const val SAVED = "(w.address IS NOT NULL OR w.watch = 1)"

        fun btcOwners(db: SQLiteDatabase): Map<String, Long> =
            db.rawQuery("SELECT o.wallet_id, o.address FROM btc_own o JOIN wallets w ON w.id = o.wallet_id AND $SAVED", null)
                .use { c -> buildMap { while (c.moveToNext()) put(c.getString(1).lowercase(), c.getLong(0)) } }

        const val BTC_RECEIVE = "SELECT w.id, COALESCE(s.receive_address, CASE WHEN s.wallet_id IS NULL OR s.used_receive = '' THEN w.btc_address END) " +
            "FROM wallets w LEFT JOIN btc_scan s ON s.wallet_id = w.id WHERE w.btc_address IS NOT NULL"

        val ROW_TABLES = setOf(Table.WALLET, Table.TX, Table.BALANCE, Table.HISTORY_PROGRESS, Table.WALLET_META, Table.PHRASE_SCAN, Table.ASSET_SORT, Table.BTC_SCAN, Table.NOTIFY)
    }

    suspend fun rename(id: Long, name: String) = store.write(setOf(Table.WALLET)) { db ->
        db.update("wallets", ContentValues().apply { put("name", name); putNull("name_n"); put("name_auto", 0) }, "id = $id", null)
    }

    suspend fun setBtcKey(id: Long, xpub: String, address: String) = store.write(setOf(Table.WALLET)) { db ->
        db.update("wallets", ContentValues().apply { put("btc_xpub", xpub); put("btc_address", address) }, "id = $id", null)
    }

    suspend fun owesFullScan(id: Long) = store.write(setOf(Table.BTC_SCAN)) { db ->
        db.update("btc_scan", ContentValues().apply { putNull("full_scan_at") }, "wallet_id = $id", null)
        Unit
    }

    suspend fun btcScan(id: Long): BtcScanState? = store.read { db ->
        db.rawQuery("SELECT version, used_change, next_change, full_scan_at, used_receive, probe_first, receive_cursor, shown_receive FROM btc_scan WHERE wallet_id = $id", null).use { c ->
            if (!c.moveToFirst()) return@use null
            BtcScanState(
                version = c.getInt(0),
                usedReceive = c.getString(4).split(',').mapNotNull { it.toIntOrNull() }.toSet(),
                usedChange = c.getString(1).split(',').mapNotNull { it.toIntOrNull() }.toSet(),
                nextChange = c.getInt(2),
                fullScanAt = if (c.isNull(3)) null else c.getLong(3),
                probeFirst = c.getInt(5) != 0,
                receiveCursor = c.getInt(6),
                shownReceive = c.getString(7).split(',').mapNotNull { it.toIntOrNull() }.toSet(),
            )
        }
    }

    suspend fun saveBtcScan(id: Long, s: BtcScanState) = store.write(setOf(Table.BTC_SCAN)) { db ->
        if (db.rawQuery("SELECT 1 FROM wallets WHERE id = $id", null).use { !it.moveToFirst() }) return@write
        writeScan(db, id, s)
    }

    private fun writeScan(db: SQLiteDatabase, id: Long, s: BtcScanState) {
        val v = ContentValues().apply {
            put("version", s.version)
            put("used_change", s.usedChange.sorted().joinToString(","))
            put("used_receive", s.usedReceive.sorted().joinToString(","))
            put("shown_receive", s.shownReceive.sorted().joinToString(","))
            put("next_change", s.nextChange)
            put("full_scan_at", s.fullScanAt)
            put("probe_first", if (s.probeFirst) 1 else 0)
        }
        if (db.update("btc_scan", v, "wallet_id = $id", null) == 0) db.insertOrThrow("btc_scan", null, v.apply { put("wallet_id", id) })
    }

    suspend fun btcReceive(id: Long): String? = store.read { db ->
        db.rawQuery(BTC_RECEIVE + " AND w.id = $id", null).use { c -> if (c.moveToFirst()) c.getString(1) else null }
    }

    suspend fun saveBtcState(id: Long, scan: BtcScanState?, issued: Collection<BtcIssued>, receive: Pair<Int, String>?) =
        store.write(setOf(Table.BTC_SCAN)) { db ->
            if (db.rawQuery("SELECT 1 FROM wallets WHERE id = $id", null).use { !it.moveToFirst() }) return@write
            scan?.let { writeScan(db, id, it) }
            insertIssued(db, id, issued)
            receive?.let { (cursor, address) ->
                db.execSQL(
                    "UPDATE btc_scan SET receive_cursor = ?, receive_address = ? WHERE wallet_id = ? AND (receive_cursor < ? OR receive_address IS NULL) AND receive_cursor <= ?",
                    arrayOf<Any>(cursor, address, id, cursor, cursor),
                )
            }
        }

    suspend fun saveBtcIssued(id: Long, issued: Collection<BtcIssued>) {
        if (issued.isEmpty()) return
        store.write(setOf(Table.BTC_SCAN)) { db ->
            if (db.rawQuery("SELECT 1 FROM wallets WHERE id = $id", null).use { !it.moveToFirst() }) return@write
            insertIssued(db, id, issued)
        }
    }

    private fun insertIssued(db: SQLiteDatabase, id: Long, issued: Collection<BtcIssued>) {
        for (a in issued) db.execSQL(
            "INSERT OR IGNORE INTO btc_address (wallet_id, branch, idx, address) VALUES (?, ?, ?, ?)",
            arrayOf<Any>(id, a.branch, a.index, a.address.lowercase()),
        )
    }

    suspend fun btcIssuedCount(id: Long): Int = store.read { db ->
        db.rawQuery("SELECT COUNT(*) FROM btc_address WHERE wallet_id = $id", null).use { c -> c.moveToFirst(); c.getInt(0) }
    }

    suspend fun btcIssuedIndexes(id: Long): Set<Pair<Int, Int>> = store.read { db ->
        db.rawQuery("SELECT branch, idx FROM btc_address WHERE wallet_id = $id", null).use { c -> buildSet { while (c.moveToNext()) add(c.getInt(0) to c.getInt(1)) } }
    }

    suspend fun btcOwners(): Map<String, Long> = store.read { db -> Wallets.btcOwners(db) }

    fun observeBtcOwners(): Flow<Map<String, Long>> =
        store.observe(setOf(Table.BTC_SCAN, Table.WALLET)) { db -> Wallets.btcOwners(db) }.distinctUntilChanged()

    fun btcReceive(): Flow<Map<Long, String>> =
        store.observe(setOf(Table.BTC_SCAN, Table.WALLET)) { db ->
            db.rawQuery(BTC_RECEIVE, null).use { c -> buildMap { while (c.moveToNext()) if (!c.isNull(1)) put(c.getLong(0), c.getString(1)) } }
        }.distinctUntilChanged()

    suspend fun setGroupAddress(id: Long, groupAddress: String) = store.write(setOf(Table.WALLET)) { db ->
        db.update("wallets", ContentValues().apply { put("phrase_id", groupAddress) }, "id = $id", null)
    }

    suspend fun saveScan(groupAddress: String, funded: Collection<Int>) = store.write(setOf(Table.PHRASE_SCAN)) { db ->
        funded.forEach { i ->
            db.insertWithOnConflict(
                "phrase_scan", null,
                ContentValues().apply {
                    put("phrase_id", groupAddress)
                    put("idx", i)
                },
                SQLiteDatabase.CONFLICT_IGNORE,
            )
        }
    }

    suspend fun funded(groupAddress: String): Set<Int> = store.read { db ->
        db.rawQuery("SELECT idx FROM phrase_scan WHERE phrase_id = ?", arrayOf(groupAddress)).use { c ->
            buildSet { while (c.moveToNext()) add(c.getInt(0)) }
        }
    }

    suspend fun removeRows(id: Long) = store.write(ROW_TABLES) { db -> deleteRows(db, id) }

    internal fun deleteRows(db: SQLiteDatabase, id: Long) {
        val groupAddress = db.rawQuery("SELECT phrase_id FROM wallets WHERE id = $id", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
        listOf("tx", "balance", "history_progress", "wallet_meta", "asset_sort", "btc_scan", "btc_address", "notify_baseline", "notify_chain", "notified").forEach { db.delete(it, "wallet_id = $id", null) }
        db.delete("wallets", "id = $id", null)
        readRecovered(db).takeIf { id in it }?.let { setRecovered(db, it - id) }
        if (groupAddress != null) {
            val others = db.rawQuery("SELECT COUNT(*) FROM wallets WHERE phrase_id = ?", arrayOf(groupAddress)).use { c -> c.moveToFirst(); c.getInt(0) }
            if (others == 0) db.delete("phrase_scan", "phrase_id = ?", arrayOf(groupAddress))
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
    fun btcOwnerOf(address: String?, owners: Map<String, Long>?): Long? =
        address?.trim()?.takeIf { it.isNotEmpty() }?.lowercase()?.let { owners?.get(it) }

    fun ownWalletAt(address: String?, wallets: List<WalletEntry>, btcOwners: Map<String, Long>?): WalletEntry? =
        ownWalletAt(address, wallets) ?: btcOwnerOf(address, btcOwners)?.let { id -> wallets.firstOrNull { it.id == id } }

    const val MAX_NAME = 24

    const val POOL_SIZE = 25

    fun poolIndexes(held: Set<Int>, funded: Set<Int>, size: Int): List<Int> {
        val taken = held.toMutableSet()
        return List(size.coerceAtLeast(0)) { nextAccountIndex(taken, funded).also { taken += it } }
    }

    enum class NameKind { ACCOUNT, WALLET }

    data class StoredName(val text: String, val n: Int?, val auto: Boolean = false)

    fun generatedText(kind: NameKind, n: Int): String = when (kind) {
        NameKind.ACCOUNT -> "Account $n"
        NameKind.WALLET -> "Wallet $n"
    }

    fun readN(kind: NameKind, text: String?, n: Int?): Int? = n?.takeIf { text == generatedText(kind, it) }

    fun accountN(text: String?, n: Int?, accountIndex: Int?): Int? =
        if (text == null) (accountIndex ?: 0) + 1 else readN(NameKind.ACCOUNT, text, n)

    fun storedText(kind: NameKind, name: String, n: Int?): String = n?.let { generatedText(kind, it) } ?: name

    @Volatile
    var forms: (NameKind, Int) -> Set<String> = { kind, n -> setOf(generatedText(kind, n)) }

    fun taken(kind: NameKind, names: Collection<StoredName>): List<String> =
        names.flatMap { if (it.n == null) listOf(it.text) else listOf(it.text) + forms(kind, it.n) }.distinct()

    fun isFree(kind: NameKind, n: Int, names: Collection<StoredName>): Boolean {
        if (names.any { it.n == n }) return false
        val typed = names.filter { it.n == null }.map { it.text.trim().lowercase() }.toSet()
        return forms(kind, n).none { it.trim().lowercase() in typed }
    }

    private fun fits(kind: NameKind, n: Int): Boolean =
        generatedText(kind, n).length <= MAX_NAME && forms(kind, n).all { it.length <= MAX_NAME }

    fun poolAccountN(index: Int, siblings: Collection<StoredName>): Int =
        generateSequence(index + 1) { it + 1 }.first { isFree(NameKind.ACCOUNT, it, siblings) }

    fun newAccountName(walletText: String?, index: Int, siblings: Collection<StoredName>): StoredName =
        when (val a = WalletNaming.account(walletText, index, taken(NameKind.ACCOUNT, siblings))) {
            is WalletNaming.AccountName.Typed -> StoredName(a.name, null, auto = true)
            WalletNaming.AccountName.Generated -> poolAccountN(index, siblings).let { StoredName(generatedText(NameKind.ACCOUNT, it), it) }
        }

    fun defaultNumberedName(accountIndex: Int?): String = generatedText(NameKind.ACCOUNT, (accountIndex ?: 0) + 1)

    private val WALLET_N = Regex("^Wallet (\\d+)$", RegexOption.IGNORE_CASE)

    fun nextWalletN(wallets: Collection<StoredName>): Int {
        val legacy = wallets.filter { it.n == null }.mapNotNull { w ->
            WALLET_N.matchEntire(w.text.trim())?.groupValues?.get(1)?.toBigIntegerOrNull()?.takeIf { it.signum() > 0 }
        }
        val max = (legacy + wallets.mapNotNull { it.n?.toBigInteger() }).maxOrNull() ?: BigInteger.ZERO
        if (max < Int.MAX_VALUE.toBigInteger()) {
            val n = generateSequence(max.toInt() + 1) { if (it < Int.MAX_VALUE) it + 1 else null }.firstOrNull { isFree(NameKind.WALLET, it, wallets) }
            if (n != null && fits(NameKind.WALLET, n)) return n
        }
        return generateSequence(1) { it + 1 }.first { isFree(NameKind.WALLET, it, wallets) && fits(NameKind.WALLET, it) }
    }

    fun nextAccountIndex(held: Set<Int>, funded: Set<Int>): Int =
        funded.filter { it !in held }.minOrNull() ?: generateSequence(0) { it + 1 }.first { it !in held }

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

class MalformedIdList : IllegalStateException("malformed id list")

internal fun strictIds(value: String?): Set<Long> {
    if (value == null) return emptySet()
    return value.split(',').map { part ->
        if (part.isEmpty() || part.any { it !in '0'..'9' }) throw MalformedIdList()
        part.toLongOrNull()?.takeIf { it > 0 } ?: throw MalformedIdList()
    }.toSet()
}

data class BtcIssued(val branch: Int, val index: Int, val address: String)
