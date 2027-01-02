package app.flickwallet.data.store

import app.flickwallet.core.WalletNaming

import app.flickwallet.data.rpc.Clock
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.flow.Flow
import app.flickwallet.core.ChainKey
import app.flickwallet.core.ChainKind
import app.flickwallet.data.send.LookAlike

import app.flickwallet.data.btc.BtcScanState
data class WalletGroup(
    val id: Long,
    val name: String,
    val groupAddress: String?,
    val position: Long,
    val kind: String = KIND_PHRASE,
    val backupOwed: Boolean = false,
    val backupReminded: Boolean = false,
    val scanOwed: Boolean = false,
    val nameN: Int? = null,
    val target: WatchTarget? = null,
) {
    val stored: WalletRules.StoredName get() = WalletRules.StoredName(name, nameN)

    val watch: Boolean get() = kind == KIND_WATCH

    val ownName: String? get() = name.takeIf { nameN == null }

    companion object {
        const val KIND_PHRASE = "phrase"

        const val KIND_WATCH = "watch"
    }
}

data class WatchTarget(val chain: ChainKind, val accountKey: Boolean, val value: String)

sealed interface ReplaceWatch {
    data class Replaced(val groupId: Long) : ReplaceWatch
    data object Gone : ReplaceWatch
}

sealed interface WatchAdd {
    data class Added(val accountId: Long, val groupId: Long) : WatchAdd

    data class AlreadyWatched(val name: String) : WatchAdd

    data class InSigningWallet(val name: String) : WatchAdd
}

data class PoolPlan(val groupId: Long, val held: Map<Int, WalletEntry>, val want: List<Int>) {
    val derive: List<Int> get() = (held.keys + want).distinct().sorted()
}

data class FillResult(val mismatched: List<Long>, val pooled: Int)

class WalletGroups(private val store: Store) {

    suspend fun groups(): List<WalletGroup> = store.read(::readGroups)

    fun observe(): Flow<List<WalletGroup>> = store.observe(setOf(Table.WALLET_GROUP), ::readGroups)

    suspend fun markOwed(accountId: Long, backup: Boolean = false, scan: Boolean = false) = store.write(setOf(Table.WALLET_GROUP)) { db ->
        val g = groupOf(db, accountId) ?: return@write false
        val v = ContentValues().apply {
            if (backup) put("backup_owed", 1)
            if (scan) put("scan_owed", 1)
        }
        v.size() > 0 && db.update("wallet_group", v, "id = $g", null) > 0
    }

    suspend fun markBackedUp(groupId: Long) = setFlag(groupId, "backup_owed", false)

    suspend fun markReminded(groupId: Long) = setFlag(groupId, "backup_reminded", true)

    suspend fun markScanned(groupId: Long) = setFlag(groupId, "scan_owed", false)

    private suspend fun setFlag(groupId: Long, column: String, on: Boolean) = store.write(setOf(Table.WALLET_GROUP)) { db ->
        db.update("wallet_group", ContentValues().apply { put(column, if (on) 1 else 0) }, "id = $groupId", null) > 0
    }

    suspend fun ensureGroups(hasVaultFile: (Long) -> Boolean, numbers: Map<Long, Int> = emptyMap(), texts: Map<Long, String> = emptyMap()): Boolean {
        val needed = store.read { db ->
            db.rawQuery(
                "SELECT 1 FROM wallets w WHERE w.address IS NOT NULL AND w.account_index IS NOT NULL AND w.watch = 0 AND (w.group_id IS NULL OR " +
                    "(w.phrase_id IS NOT NULL AND EXISTS (SELECT 1 FROM wallet_group g WHERE g.id = w.group_id AND g.phrase_id IS NULL)))",
                null,
            ).use { it.moveToFirst() }
        }
        if (!needed) return false
        return store.write(setOf(Table.WALLET, Table.WALLET_GROUP, Table.ADDRESS_BOOK)) { db -> group(db, hasVaultFile, numbers, texts) }
    }

    private class Row(val id: Long, val groupAddress: String?, val groupId: Long?, val position: Long)

    private fun group(db: SQLiteDatabase, hasVaultFile: (Long) -> Boolean, numbers: Map<Long, Int>, texts: Map<Long, String>): Boolean {
        val rows = db.rawQuery(
            "SELECT id, phrase_id, group_id, COALESCE(position, id) FROM wallets WHERE address IS NOT NULL AND account_index IS NOT NULL AND watch = 0 ORDER BY COALESCE(position, id), id",
            null,
        ).use { c -> buildList { while (c.moveToNext()) add(Row(c.getLong(0), if (c.isNull(1)) null else c.getString(1), if (c.isNull(2)) null else c.getLong(2), c.getLong(3))) } }
        val groups = readGroups(db).associateBy { it.id }.toMutableMap()
        fun byPhrase(groupAddress: String, except: Long? = null) = groups.values.firstOrNull { it.id != except && it.groupAddress.equals(groupAddress, ignoreCase = true) }
        var changed = false
        val now = Clock.System.nowMs()
        for (r in rows) {
            val current = r.groupId?.let { groups[it] }
            if (current != null) {
                if (current.groupAddress != null || r.groupAddress == null) continue
                val target = byPhrase(r.groupAddress, except = current.id)
                if (target == null) {
                    db.update("wallet_group", ContentValues().apply { put("phrase_id", r.groupAddress) }, "id = ${current.id}", null)
                    groups[current.id] = current.copy(groupAddress = r.groupAddress)
                } else {
                    moveAccount(db, r.id, current.id, target.id)
                }
                changed = true
                continue
            }
            val target = r.groupAddress?.let { byPhrase(it) } ?: run {
                val stored = groups.values.map { it.stored }
                val typed = texts[r.id]?.let { WalletNaming.check(it, WalletRules.taken(WalletRules.NameKind.WALLET, stored)) as? WalletNaming.Check.Ok }?.name
                val n = if (typed != null) null else numbers[r.id]?.takeIf { WalletRules.isFree(WalletRules.NameKind.WALLET, it, stored) } ?: WalletRules.nextWalletN(stored)
                val name = typed ?: WalletRules.generatedText(WalletRules.NameKind.WALLET, n!!)
                val position = (groups.values.maxOfOrNull { it.position } ?: 0L) + 1
                val id = db.insertOrThrow(
                    "wallet_group", null,
                    ContentValues().apply {
                        put("kind", WalletGroup.KIND_PHRASE)
                        put("name", name)
                        if (n != null) put("name_n", n) else putNull("name_n")
                        if (r.groupAddress != null) put("phrase_id", r.groupAddress) else putNull("phrase_id")
                        put("position", position)
                        put("created_at", now)
                    },
                )
                WalletGroup(id, name, r.groupAddress, position, nameN = n).also { groups[id] = it }
            }
            db.update("wallets", ContentValues().apply { put("group_id", target.id) }, "id = ${r.id}", null)
            if (hasVaultFile(r.id)) db.insertWithOnConflict("vault", null, ContentValues().apply { put("id", r.id); put("group_id", target.id) }, SQLiteDatabase.CONFLICT_IGNORE)
            changed = true
        }
        return changed
    }

    private fun moveAccount(db: SQLiteDatabase, accountId: Long, from: Long, to: Long) {
        db.update("wallets", ContentValues().apply { put("group_id", to) }, "id = $accountId", null)
        db.update("vault", ContentValues().apply { put("group_id", to) }, "group_id = $from", null)
        val left = db.rawQuery("SELECT COUNT(*) FROM wallets WHERE group_id = $from", null).use { c -> c.moveToFirst(); c.getInt(0) }
        if (left == 0) {
            db.delete("account_key", "group_id = $from", null)
            db.execSQL("UPDATE OR IGNORE address_book SET group_id = $to WHERE group_id = $from")
            db.delete("address_book", "group_id = $from", null)
            db.delete("wallet_group", "id = $from", null)
            renumber(db, readGroups(db).map { it.id })
        }
    }

    suspend fun reorderGroups(ids: List<Long>): Boolean = store.write(setOf(Table.WALLET_GROUP, Table.WALLET)) { db ->
        val now = readGroups(db)
        val known = now.map { it.id }.toSet()
        val first = ids.distinct().filter { it in known }
        val order = first + now.map { it.id }.filter { it !in first }
        if (order == now.map { it.id } && now.mapIndexed { i, g -> g.position == i + 1L }.all { it }) return@write false
        renumber(db, order)
        true
    }

    private fun renumber(db: SQLiteDatabase, order: List<Long>) {
        order.forEachIndexed { i, id -> db.update("wallet_group", ContentValues().apply { put("position", i + 1L) }, "id = $id", null) }
    }

    suspend fun vaultMap(): Map<Long, Long> = store.read(::readVaultMap)

    private fun readVaultMap(db: SQLiteDatabase): Map<Long, Long> =
        db.rawQuery(
            "SELECT w.id, COALESCE((SELECT v.id FROM vault v WHERE v.id = w.id AND v.group_id = w.group_id), (SELECT MIN(v.id) FROM vault v WHERE v.group_id = w.group_id)) " +
                "FROM wallets w WHERE w.group_id IS NOT NULL",
            null,
        ).use { c -> buildMap { while (c.moveToNext()) if (!c.isNull(1)) put(c.getLong(0), c.getLong(1)) } }

    suspend fun rowsGone(walletIds: Collection<Long>, vaultIds: Collection<Long>): Boolean = store.read { db ->
        fun none(table: String, ids: Collection<Long>) = ids.isEmpty() ||
            db.rawQuery("SELECT 1 FROM $table WHERE id IN (${ids.joinToString(",")}) LIMIT 1", null).use { !it.moveToFirst() }
        none("wallets", walletIds) && none("vault", vaultIds)
    }

    suspend fun wipeToken(): String? = store.read { db ->
        db.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(WIPE_TOKEN)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }

    suspend fun setWipeToken(token: String) = store.write(setOf(Table.META)) { db ->
        db.insertWithOnConflict("meta", null, ContentValues().apply { put("key", WIPE_TOKEN); put("value", token) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    suspend fun vaultIds(groupId: Long): List<Long> = store.read { db ->
        db.rawQuery("SELECT id FROM vault WHERE group_id = $groupId ORDER BY id", null).use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }
    }

    suspend fun poolPlanFor(accountId: Long, size: Int = WalletRules.POOL_SIZE): PoolPlan? = store.read { db ->
        val groupId = db.rawQuery("SELECT group_id FROM wallets WHERE id = $accountId", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
            ?: return@read null
        planOf(db, groupId, size)
    }

    suspend fun poolPlan(groupId: Long, size: Int = WalletRules.POOL_SIZE): PoolPlan = store.read { db -> planOf(db, groupId, size) }

    private fun planOf(db: SQLiteDatabase, groupId: Long, size: Int): PoolPlan {
        val held = accountsOf(db, groupId).filter { it.accountIndex != null }.associateBy { it.accountIndex!! }
        val want = WalletRules.poolIndexes(held.keys, fundedOf(db, groupId), size)
        return PoolPlan(groupId, held, want)
    }

    suspend fun applyKeys(groupId: Long, rows: List<ChainKey>, opened: Long? = null): FillResult = store.write(setOf(Table.WALLET, Table.ACCOUNT_KEY)) { db ->
        val held = accountsOf(db, groupId).filter { it.accountIndex != null }.associateBy { it.accountIndex!! }
        val mismatched = ArrayList<Long>()
        val good = ArrayList<List<ChainKey>>()
        for ((index, derived) in rows.groupBy { it.index }) {
            val h = held[index]
            if (h == null) {
                good += derived
                continue
            }
            val stored = cachedKeys(h) + storedRows(db, groupId, index).filter { it.chain !in CACHE_COLUMN }
            val checks = stored.map { s -> derived.firstOrNull { it.chain == s.chain }?.let { d -> LookAlike.same(s.address, d.address, s.chain) && (s.pub == null || s.pub == d.pub) } }
            if (null in checks) continue
            val bad = false in checks
            db.update("wallets", ContentValues().apply { put("key_mismatch", if (bad) 1 else 0) }, "id = ${h.id}", null)
            if (bad) {
                mismatched += h.id
                db.delete("account_key", "group_id = $groupId AND account_index = $index", null)
                continue
            }
            for ((column, value) in cacheColumns(derived).valueSet()) {
                db.execSQL("UPDATE wallets SET $column = COALESCE($column, ?) WHERE id = ${h.id}", arrayOf(value))
            }
            good += derived
        }
        val trusted = opened == null || opened !in mismatched
        for (derived in good) {
            if (!trusted && derived.first().index !in held) continue
            derived.forEach { putKey(db, groupId, it.index, it.chain.name, it.pub, it.address) }
        }
        FillResult(mismatched, pooledOf(db, groupId).size)
    }

    private fun storedRows(db: SQLiteDatabase, groupId: Long, index: Int): List<ChainKey> =
        db.rawQuery("SELECT chain, pub, address FROM account_key WHERE group_id = $groupId AND account_index = $index", null).use { k ->
            buildList {
                while (k.moveToNext()) {
                    val chain = ChainKind.entries.firstOrNull { it.name == k.getString(0) } ?: continue
                    add(ChainKey(index, chain, if (k.isNull(1)) null else k.getString(1), k.getString(2)))
                }
            }
        }

    private fun cachedKeys(e: WalletEntry): List<ChainKey> = cachedKeys(e.accountIndex ?: 0, e.address, e.btcXpub, e.btcAddress)

    private fun cachedKeys(index: Int, address: String?, btcXpub: String?, btcAddress: String?): List<ChainKey> = listOfNotNull(
        address?.takeIf { it.isNotEmpty() }?.let { ChainKey(index, ChainKind.ETH, null, it) },
        btcAddress?.let { ChainKey(index, ChainKind.BTC, btcXpub, it) },
    )

    private fun cacheColumns(keys: Collection<ChainKey>) = ContentValues().apply {
        for (k in keys) when (k.chain) {
            ChainKind.ETH -> put("address", k.address)
            ChainKind.BTC -> { put("btc_xpub", k.pub); put("btc_address", k.address) }
            else -> Unit
        }
    }

    private fun putKey(db: SQLiteDatabase, groupId: Long, index: Int, chain: String, pub: String?, address: String) =
        db.insertWithOnConflict(
            "account_key", null,
            ContentValues().apply {
                put("group_id", groupId)
                put("account_index", index)
                put("chain", chain)
                if (pub != null) put("pub", pub) else putNull("pub")
                put("address", address)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )

    suspend fun keys(walletId: Long): Map<ChainKind, ChainKey> = store.read { db -> keysOf(db, walletId) }

    private fun keysOf(db: SQLiteDatabase, walletId: Long): Map<ChainKind, ChainKey> {
        val out = LinkedHashMap<ChainKind, ChainKey>()
        db.rawQuery("SELECT group_id, account_index, address, btc_xpub, btc_address FROM wallets WHERE id = $walletId", null).use { c ->
            if (!c.moveToFirst()) return out
            val group = if (c.isNull(0)) null else c.getLong(0)
            val index = if (c.isNull(1)) null else c.getInt(1)
            if (group != null && index != null) storedRows(db, group, index).forEach { out[it.chain] = it }
            cachedKeys(index ?: 0, c.getString(2), c.getString(3), c.getString(4)).forEach { out[it.chain] = it }
        }
        shareEvmAddress(out)
        return out
    }

    private fun shareEvmAddress(keys: MutableMap<ChainKind, ChainKey>) {
        val eth = keys[ChainKind.ETH] ?: return
        keys[ChainKind.BNB] = eth.copy(chain = ChainKind.BNB)
    }

    suspend fun ethAddresses(groupId: Long, indexes: Collection<Int>): Map<Int, String> = store.read { db ->
        db.rawQuery("SELECT account_index, address FROM account_key WHERE group_id = $groupId AND chain = ?", arrayOf(ChainKind.ETH.name)).use { c ->
            buildMap { while (c.moveToNext()) if (c.getInt(0) in indexes) put(c.getInt(0), c.getString(1)) }
        }
    }

    suspend fun hasChainKeys(chain: ChainKind): Boolean = store.read { db ->
        db.rawQuery("SELECT 1 FROM account_key WHERE chain = ? LIMIT 1", arrayOf(chain.name)).use { it.moveToFirst() }
    }

    suspend fun missingChainKey(chain: ChainKind): Set<Long> = store.read { db ->
        val lacks = CACHE_COLUMN[if (chain == ChainKind.BNB) ChainKind.ETH else chain]?.let { "w.$it IS NULL" }
            ?: "NOT EXISTS (SELECT 1 FROM account_key k WHERE k.group_id = w.group_id AND k.account_index = w.account_index AND k.chain = '${chain.name}')"
        db.rawQuery("SELECT w.id FROM wallets w WHERE w.address IS NOT NULL AND w.account_index IS NOT NULL AND w.key_mismatch = 0 AND w.watch = 0 AND $lacks", null)
            .use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }
    }

    suspend fun pooledCount(groupId: Long): Int = store.read { db -> pooledOf(db, groupId).size }

    fun observePooled(): Flow<Map<Long, Int>> = store.observe(setOf(Table.ACCOUNT_KEY, Table.WALLET, Table.WALLET_GROUP)) { db ->
        readGroups(db).associate { it.id to pooledOf(db, it.id).size }
    }

    private fun pooledOf(db: SQLiteDatabase, groupId: Long): Map<Int, Map<ChainKind, ChainKey>> {
        val held = accountsOf(db, groupId).mapNotNull { it.accountIndex }.toSet()
        val rows = HashMap<Int, MutableMap<ChainKind, ChainKey>>()
        db.rawQuery("SELECT account_index, chain, pub, address FROM account_key WHERE group_id = $groupId", null).use { c ->
            while (c.moveToNext()) {
                val chain = ChainKind.entries.firstOrNull { it.name == c.getString(1) } ?: continue
                val k = ChainKey(c.getInt(0), chain, if (c.isNull(2)) null else c.getString(2), c.getString(3))
                if (chain == ChainKind.BTC && k.pub == null) continue
                rows.getOrPut(k.index) { HashMap() }[chain] = k
            }
        }
        rows.values.forEach(::shareEvmAddress)
        return rows.filter { (i, m) -> i !in held && m.keys.containsAll(ChainKind.entries) }
    }

    suspend fun addFromPool(groupId: Long, newId: Long, nowMs: Long, name: String? = null, index: Int? = null, position: Long? = null, contiguous: Boolean = false, nameN: Int? = null, nameAuto: Boolean = false): WalletEntry? =
        store.write(poolTables) { db -> insertFromPool(db, groupId, newId, nowMs, name, index, position, contiguous, nameN, nameAuto) }

    suspend fun addAllFromPool(groupId: Long, added: List<Pair<Int, Long>>, nowMs: Long): List<WalletEntry>? = try {
        store.write(poolTables) { db ->
            val entries = added.map { (index, newId) -> insertFromPool(db, groupId, newId, nowMs, null, index, null, contiguous = false, nameN = null, nameAuto = false) ?: throw PoolIndexMissing() }
            val held = accountsOf(db, groupId).mapNotNull { it.accountIndex }.sorted()
            if (held != held.indices.toList()) throw PoolIndexMissing()
            entries
        }
    } catch (_: PoolIndexMissing) {
        null
    }

    private class PoolIndexMissing : RuntimeException()

    suspend fun importsOwed(): Map<Long, Int> = store.read { db -> readImportsOwed(db) }

    suspend fun setImportOwed(accountId: Long, count: Int?) = store.write(setOf(Table.META)) { db ->
        val owed = readImportsOwed(db).toMutableMap()
        if (count == null) owed.remove(accountId) else owed[accountId] = count
        if (owed.isEmpty()) {
            db.delete("meta", "key = ?", arrayOf(importOwedKey))
        } else {
            val value = owed.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }
            db.insertWithOnConflict("meta", null, ContentValues().apply { put("key", importOwedKey); put("value", value) }, SQLiteDatabase.CONFLICT_REPLACE)
        }
        Unit
    }

    private fun readImportsOwed(db: SQLiteDatabase): Map<Long, Int> =
        db.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(importOwedKey)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
            ?.split(',')
            ?.mapNotNull { part ->
                val kv = part.split(':')
                val id = kv.getOrNull(0)?.toLongOrNull()
                val n = kv.getOrNull(1)?.toIntOrNull()
                if (kv.size == 2 && id != null && n != null) id to n else null
            }
            ?.toMap()
            .orEmpty()

    private val importOwedKey = "import_owed"

    suspend fun importHalfIds(): Set<Long> = store.read { db -> readImportHalf(db) }

    suspend fun setImportHalf(id: Long, on: Boolean) = store.write(setOf(Table.META)) { db ->
        val ids = readImportHalf(db).toMutableSet()
        if (on) ids += id else ids -= id
        if (ids.isEmpty()) {
            db.delete("meta", "key = ?", arrayOf(importHalfKey))
        } else {
            db.insertWithOnConflict("meta", null, ContentValues().apply { put("key", importHalfKey); put("value", ids.sorted().joinToString(",")) }, SQLiteDatabase.CONFLICT_REPLACE)
        }
        Unit
    }

    suspend fun removeUnsaved(accountId: Long, marked: Boolean, owned: () -> Boolean = { true }): List<Long>? =
        store.write(Wallets.ROW_TABLES + setOf(Table.WALLET_GROUP, Table.ACCOUNT_KEY, Table.ADDRESS_BOOK)) { db ->
            val row = db.rawQuery("SELECT CASE WHEN watch = 1 THEN 'watch' ELSE address END FROM wallets WHERE id = $accountId", null).use { c -> if (c.moveToFirst()) (c.getString(0) ?: "") else null }
            if (!row.isNullOrEmpty()) return@write null
            val wallets = Wallets(store)
            if (accountId in wallets.readRecovered(db)) return@write null
            if ((accountId in readImportHalf(db)) != marked) return@write null
            if (!owned()) return@write null
            detach(db, accountId).also { wallets.deleteRows(db, accountId) }
        }

    private fun readImportHalf(db: SQLiteDatabase): Set<Long> =
        strictIds(db.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(importHalfKey)).use { c -> if (c.moveToFirst()) c.getString(0) else null })

    private val importHalfKey = "import_half"
    private val WIPE_TOKEN = "wipe_token"

    private val poolTables = setOf(Table.WALLET, Table.META, Table.NOTIFY, Table.BTC_SCAN, Table.ACCOUNT_KEY)

    private fun insertFromPool(db: SQLiteDatabase, groupId: Long, newId: Long, nowMs: Long, name: String?, index: Int?, atPosition: Long?, contiguous: Boolean, nameN: Int?, nameAuto: Boolean): WalletEntry? {
            val group = readGroups(db).firstOrNull { it.id == groupId } ?: return null
            val pooled = pooledOf(db, groupId)
            if (pooled.isEmpty()) return null
            val accounts = accountsOf(db, groupId)
            val held = accounts.mapNotNull { it.accountIndex }.toSet()
            if (contiguous && (index == null || (0 until index).any { it !in held })) return null
            val chosen = if (index != null) {
                index.takeIf { it in pooled } ?: return null
            } else {
                generateSequence(0) { it + 1 }.first { it !in held }.takeIf { it in pooled } ?: return null
            }
            val k = pooled.getValue(chosen)
            val address = k.getValue(ChainKind.ETH).address
            val siblings = accounts.map { it.stored }
            val typed = name?.trim()?.takeIf { nameN == null && WalletRules.checkName(it, WalletRules.taken(WalletRules.NameKind.ACCOUNT, siblings)) == WalletRules.NameCheck.Ok }
            val restored = typed?.let { WalletRules.StoredName(it, null, auto = nameAuto) }
                ?: nameN?.takeIf { WalletRules.isFree(WalletRules.NameKind.ACCOUNT, it, siblings) }?.let { WalletRules.StoredName(WalletRules.generatedText(WalletRules.NameKind.ACCOUNT, it), it) }
            val named = restored ?: WalletRules.newAccountName(group.ownName, chosen, siblings)
            val n = named.n
            val rowName = named.text
            val position = atPosition ?: gapPosition(db, accounts, chosen)
                ?: (db.rawQuery("SELECT MAX(COALESCE(position, id)) FROM wallets", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L } + 1)
                    .coerceAtLeast(newId)
            db.insertOrThrow(
                "wallets", null,
                ContentValues().apply {
                    put("id", newId)
                    put("account_index", chosen)
                    putAll(cacheColumns(k.values))
                    put("created_at", nowMs)
                    put("name", rowName)
                    if (n != null) put("name_n", n)
                    if (named.auto) put("name_auto", 1)
                    if (group.groupAddress != null) put("phrase_id", group.groupAddress)
                    put("position", position)
                    put("group_id", groupId)
                },
            )
            db.execSQL(
                "INSERT OR REPLACE INTO meta (key, value) SELECT 'next_wallet_id', CAST(MAX(COALESCE((SELECT CAST(value AS INTEGER) FROM meta WHERE key = 'next_wallet_id'), 1), ?) AS TEXT)",
                arrayOf<Any>(newId + 1),
            )
            NoticeBaselines.open(db, newId, nowMs)
            val probe = BtcScanState.probe()
            db.insertWithOnConflict(
                "btc_scan", null,
                ContentValues().apply {
                    put("wallet_id", newId)
                    put("version", probe.version)
                    put("used_change", "")
                    put("used_receive", "")
                    put("next_change", 0)
                    putNull("full_scan_at")
                    put("probe_first", 1)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            val btc = k.getValue(ChainKind.BTC)
            return WalletEntry(newId, rowName, address, chosen, group.groupAddress, position, btc.pub, btc.address, groupId, nameN = n, gen = store.generation, nameAuto = named.auto)
    }

    private fun gapPosition(db: SQLiteDatabase, accounts: List<WalletEntry>, chosen: Int): Long? {
        val indexed = accounts.filter { it.accountIndex != null }
        if (indexed.none { it.accountIndex!! > chosen }) return null
        indexed.filter { it.accountIndex!! < chosen }.maxByOrNull { it.accountIndex!! }?.let { return it.position }
        val ordered = accounts.sortedWith(compareBy({ it.position }, { it.id }))
        val first = ordered.first().position
        ordered.forEachIndexed { i, e ->
            db.update("wallets", ContentValues().apply { put("position", first + 1 + i) }, "id = ${e.id}", null)
        }
        return first
    }

    sealed interface HideResult {
        data object Ok : HideResult
        data object NotFound : HideResult
        data object LastShown : HideResult
        data object SendInFlight : HideResult
    }

    suspend fun sendInFlight(accountId: Long): Boolean = store.read { db -> sendInFlight(db, accountId) }

    private fun sendInFlight(db: SQLiteDatabase, accountId: Long): Boolean = db.rawQuery(
        "SELECT 1 FROM tx WHERE wallet_id = $accountId AND log_index = -1 AND direction = 'OUT' AND status IN ('SIGNED','PENDING','UNSEEN') AND raw IS NOT NULL LIMIT 1", null,
    ).use { it.moveToFirst() }

    suspend fun hide(accountId: Long): HideResult = store.write(setOf(Table.WALLET)) { db ->
        val groupId = db.rawQuery("SELECT group_id FROM wallets WHERE id = $accountId", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
            ?: return@write HideResult.NotFound
        val shown = accountsOf(db, groupId).filter { !it.hidden && it.address != null }
        if (shown.none { it.id == accountId }) return@write HideResult.Ok
        if (shown.size == 1) return@write HideResult.LastShown
        if (sendInFlight(db, accountId)) return@write HideResult.SendInFlight
        db.update("wallets", ContentValues().apply { put("hidden", 1) }, "id = $accountId", null)
        HideResult.Ok
    }

    suspend fun show(accountId: Long) = store.write(setOf(Table.WALLET)) { db ->
        db.update("wallets", ContentValues().apply { put("hidden", 0) }, "id = $accountId", null)
    }

    suspend fun renameGroup(groupId: Long, name: String): WalletRules.NameCheck = store.write(setOf(Table.WALLET_GROUP)) { db ->
        val check = WalletRules.checkName(name, WalletRules.taken(WalletRules.NameKind.WALLET, readGroups(db).filter { it.id != groupId }.map { it.stored }))
        if (check == WalletRules.NameCheck.Ok) db.update("wallet_group", ContentValues().apply { put("name", name.trim()); putNull("name_n") }, "id = $groupId", null)
        check
    }

    suspend fun renameAccount(accountId: Long, name: String): WalletRules.NameCheck = store.write(setOf(Table.WALLET)) { db ->
        val others = groupOf(db, accountId)?.let { g -> accountsOf(db, g).filter { it.id != accountId }.map { it.stored } } ?: emptyList()
        val check = WalletRules.checkName(name, WalletRules.taken(WalletRules.NameKind.ACCOUNT, others))
        if (check == WalletRules.NameCheck.Ok) db.update("wallets", ContentValues().apply { put("name", name.trim()); putNull("name_n"); put("name_auto", 0) }, "id = $accountId", null)
        check
    }

    suspend fun accounts(groupId: Long): List<WalletEntry> = store.read { db -> accountsOf(db, groupId) }

    suspend fun detachAccount(accountId: Long): List<Long> = store.write(setOf(Table.WALLET, Table.WALLET_GROUP, Table.ACCOUNT_KEY, Table.ADDRESS_BOOK)) { db -> detach(db, accountId) }

    suspend fun detachAndRemove(accountId: Long): List<Long> =
        store.write(Wallets.ROW_TABLES + setOf(Table.WALLET_GROUP, Table.ACCOUNT_KEY, Table.ADDRESS_BOOK)) { db ->
            detach(db, accountId).also { Wallets(store).deleteRows(db, accountId) }
        }

    private fun detach(db: SQLiteDatabase, accountId: Long): List<Long> {
        val groupId = db.rawQuery("SELECT group_id FROM wallets WHERE id = $accountId", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
            ?: return listOf(accountId)
        val others = db.rawQuery("SELECT COUNT(*) FROM wallets WHERE group_id = $groupId AND id != $accountId", null).use { c -> c.moveToFirst(); c.getInt(0) }
        val vaults = db.rawQuery("SELECT id FROM vault WHERE group_id = $groupId ORDER BY id", null).use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }
        if (others == 0) {
            db.delete("vault", "group_id = $groupId", null)
            db.delete("account_key", "group_id = $groupId", null)
            db.delete("address_book", "group_id = $groupId", null)
            db.delete("watch_target", "group_id = $groupId", null)
            db.delete("wallet_group", "id = $groupId", null)
            renumber(db, readGroups(db).map { it.id })
            return vaults
        }
        db.update("wallets", ContentValues().apply { putNull("group_id") }, "id = $accountId", null)
        return if (accountId in vaults && vaults.size > 1) {
            db.delete("vault", "id = $accountId", null)
            listOf(accountId)
        } else {
            emptyList()
        }
    }

    suspend fun watchConflict(target: WatchTarget): WatchAdd? = store.read { db -> conflictOf(db, target) }

    private fun conflictOf(db: SQLiteDatabase, t: WatchTarget): WatchAdd? {
        fun groupName(sql: String, vararg args: String): String? =
            db.rawQuery(sql, args).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
        groupName("SELECT g.name FROM watch_target w JOIN wallet_group g ON g.id = w.group_id WHERE w.chain = ? AND w.value = ? COLLATE NOCASE", t.chain.name, t.value)
            ?.let { return WatchAdd.AlreadyWatched(it) }
        val byGroup = "SELECT g.name FROM wallet_group g WHERE g.kind <> '${WalletGroup.KIND_WATCH}' AND g.id IN "
        val signing = when {
            t.chain == ChainKind.BTC && t.accountKey ->
                groupName("$byGroup (SELECT group_id FROM wallets WHERE btc_xpub = ? UNION SELECT group_id FROM account_key WHERE chain = 'BTC' AND pub = ?) ORDER BY g.position LIMIT 1", t.value, t.value)
            t.chain == ChainKind.BTC ->
                groupName(
                    "$byGroup (SELECT group_id FROM wallets WHERE btc_address = ? COLLATE NOCASE UNION SELECT w.group_id FROM btc_address a JOIN wallets w ON w.id = a.wallet_id WHERE a.address = ? COLLATE NOCASE " +
                        "UNION SELECT group_id FROM account_key WHERE chain = 'BTC' AND address = ? COLLATE NOCASE) ORDER BY g.position LIMIT 1",
                    t.value, t.value, t.value,
                )
            t.chain == ChainKind.ETH ->
                groupName("$byGroup (SELECT group_id FROM wallets WHERE address = ? COLLATE NOCASE UNION SELECT group_id FROM account_key WHERE chain = 'ETH' AND address = ? COLLATE NOCASE) ORDER BY g.position LIMIT 1", t.value, t.value)
            else -> groupName("$byGroup (SELECT group_id FROM account_key WHERE chain = ? AND address = ?) ORDER BY g.position LIMIT 1", t.chain.name, t.value)
        }
        return signing?.let { WatchAdd.InSigningWallet(it) }
    }

    suspend fun addWatch(target: WatchTarget, newId: Long, nowMs: Long, name: String?, btcAddress: String? = null): WatchAdd =
        store.write(setOf(Table.WALLET, Table.WALLET_GROUP, Table.ACCOUNT_KEY, Table.META, Table.NOTIFY)) { db ->
            conflictOf(db, target)?.let { return@write it }
            require(target.chain != ChainKind.BTC || !target.accountKey || btcAddress != null) { "an account key needs its 0/0 address" }
            val groups = readGroups(db)
            val stored = groups.map { it.stored }
            val typed = name?.let { WalletNaming.check(it, WalletRules.taken(WalletRules.NameKind.WALLET, stored)) as? WalletNaming.Check.Ok }?.name
            val n = if (typed != null) null else WalletRules.nextWalletN(stored)
            val groupName = typed ?: WalletRules.generatedText(WalletRules.NameKind.WALLET, n!!)
            val groupId = db.insertOrThrow(
                "wallet_group", null,
                ContentValues().apply {
                    put("kind", WalletGroup.KIND_WATCH)
                    put("name", groupName)
                    if (n != null) put("name_n", n) else putNull("name_n")
                    putNull("phrase_id")
                    put("position", (groups.maxOfOrNull { it.position } ?: 0L) + 1)
                    put("created_at", nowMs)
                },
            )
            val position = (db.rawQuery("SELECT MAX(COALESCE(position, id)) FROM wallets", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L } + 1).coerceAtLeast(newId)
            db.insertOrThrow(
                "wallets", null,
                ContentValues().apply {
                    put("id", newId)
                    put("account_index", 0)
                    put("created_at", nowMs)
                    put("name", WalletRules.generatedText(WalletRules.NameKind.ACCOUNT, 1))
                    put("name_n", 1)
                    put("position", position)
                    put("group_id", groupId)
                    put("watch", 1)
                    when (target.chain) {
                        ChainKind.ETH -> put("address", target.value)
                        ChainKind.BTC -> if (target.accountKey) { put("btc_xpub", target.value); put("btc_address", btcAddress) } else put("btc_address", target.value)
                        ChainKind.TRON, ChainKind.SOLANA -> Unit
                        ChainKind.BNB -> throw IllegalArgumentException("no BNB watch-only wallet")
                    }
                },
            )
            if (target.chain == ChainKind.TRON || target.chain == ChainKind.SOLANA) putKey(db, groupId, 0, target.chain.name, null, target.value)
            db.insertOrThrow(
                "watch_target", null,
                ContentValues().apply {
                    put("group_id", groupId)
                    put("chain", target.chain.name)
                    put("kind", if (target.accountKey) TARGET_ACCOUNT_KEY else TARGET_ADDRESS)
                    put("value", target.value)
                },
            )
            db.execSQL(
                "INSERT OR REPLACE INTO meta (key, value) SELECT 'next_wallet_id', CAST(MAX(COALESCE((SELECT CAST(value AS INTEGER) FROM meta WHERE key = 'next_wallet_id'), 1), ?) AS TEXT)",
                arrayOf<Any>(newId + 1),
            )
            NoticeBaselines.open(db, newId, nowMs)
            WatchAdd.Added(newId, groupId)
        }

    suspend fun replaceWatch(watchId: Long, importId: Long, address: String, nowMs: Long, hasVaultFile: (Long) -> Boolean): ReplaceWatch =
        store.write(Wallets.ROW_TABLES + setOf(Table.WALLET_GROUP, Table.ACCOUNT_KEY, Table.ADDRESS_BOOK)) { db ->
            val watchGroup = db.rawQuery(
                "SELECT w.group_id FROM wallets w JOIN watch_target t ON t.group_id = w.group_id WHERE w.id = $watchId AND w.watch = 1 AND t.chain = ? AND t.value = ? COLLATE NOCASE",
                arrayOf(ChainKind.ETH.name, address),
            ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null } ?: return@write ReplaceWatch.Gone
            val old = readGroups(db).first { it.id == watchGroup }
            for (t in listOf("tx", "balance", "history_progress", "wallet_meta", "asset_sort", "notified", "notify_baseline", "notify_chain")) {
                db.execSQL("UPDATE OR IGNORE $t SET wallet_id = $importId WHERE wallet_id = $watchId")
                db.delete(t, "wallet_id = $watchId", null)
            }
            listOf("btc_scan", "btc_address").forEach { db.delete(it, "wallet_id = $watchId", null) }
            db.delete("wallets", "id = $watchId", null)
            db.delete("watch_target", "group_id = $watchGroup", null)
            db.delete("account_key", "group_id = $watchGroup", null)
            val groupId = db.insertOrThrow(
                "wallet_group", null,
                ContentValues().apply {
                    put("kind", WalletGroup.KIND_PHRASE)
                    put("name", old.name)
                    if (old.nameN != null) put("name_n", old.nameN) else putNull("name_n")
                    put("phrase_id", address)
                    put("position", old.position)
                    put("created_at", nowMs)
                },
            )
            db.update("address_book", ContentValues().apply { put("group_id", groupId) }, "group_id = $watchGroup", null)
            db.delete("wallet_group", "id = $watchGroup", null)
            val row = ContentValues().apply {
                put("account_index", 0)
                put("address", address)
                put("phrase_id", address)
                put("group_id", groupId)
                put("created_at", nowMs)
            }
            check(db.update("wallets", row, "id = $importId AND watch = 0", null) == 1) { "the import's row is missing" }
            if (hasVaultFile(importId)) db.insertWithOnConflict("vault", null, ContentValues().apply { put("id", importId); put("group_id", groupId) }, SQLiteDatabase.CONFLICT_IGNORE)
            NoticeBaselines.open(db, importId, nowMs)
            ReplaceWatch.Replaced(groupId)
        }

    fun observeRemovable(): Flow<Set<Long>> = store.observe(setOf(Table.WALLET, Table.TX, Table.BALANCE)) { db -> readRemovable(db, null) }

    suspend fun removableIds(): Set<Long> = store.read { db -> readRemovable(db, null) }

    private fun readRemovable(db: SQLiteDatabase, only: Long?): Set<Long> =
        db.rawQuery(
            "SELECT w.id FROM wallets w WHERE w.address IS NOT NULL AND w.hidden = 0 AND w.account_index IS NOT NULL" + (if (only != null) " AND w.id = $only" else "") +
                " AND NOT EXISTS (SELECT 1 FROM wallets o WHERE o.group_id = w.group_id AND o.id != w.id AND o.account_index > w.account_index)" +
                " AND NOT EXISTS (SELECT 1 FROM tx t WHERE t.wallet_id = w.id)" +
                " AND NOT EXISTS (SELECT 1 FROM balance b WHERE b.wallet_id = w.id AND LTRIM(b.units, '0') <> '')",
            null,
        ).use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }

    suspend fun removeUnused(accountId: Long): Boolean = store.write(Wallets.ROW_TABLES + setOf(Table.WALLET_GROUP, Table.ACCOUNT_KEY, Table.ADDRESS_BOOK)) { db ->
        if (accountId !in readRemovable(db, accountId)) return@write false
        val e = accountsOf(db, groupOf(db, accountId) ?: return@write false).firstOrNull { it.id == accountId } ?: return@write false
        val groupId = e.groupId!!
        val index = e.accountIndex ?: return@write false
        val others = db.rawQuery("SELECT COUNT(*) FROM wallets WHERE group_id = $groupId AND id != $accountId AND hidden = 0 AND address IS NOT NULL", null).use { c -> c.moveToFirst(); c.getInt(0) }
        if (others == 0) return@write false
        if (!e.keyMismatch) {
            for (k in cachedKeys(e)) {
                if (k.chain == ChainKind.BTC && k.pub == null) continue
                db.insertWithOnConflict(
                    "account_key", null,
                    ContentValues().apply {
                        put("group_id", groupId)
                        put("account_index", index)
                        put("chain", k.chain.name)
                        if (k.pub != null) put("pub", k.pub) else putNull("pub")
                        put("address", k.address)
                    },
                    SQLiteDatabase.CONFLICT_IGNORE,
                )
            }
        }
        Wallets(store).deleteRows(db, accountId)
        true
    }

    private fun groupOf(db: SQLiteDatabase, accountId: Long): Long? =
        db.rawQuery("SELECT group_id FROM wallets WHERE id = $accountId", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }

    private fun accountsOf(db: SQLiteDatabase, groupId: Long): List<WalletEntry> =
        db.rawQuery(
            "SELECT id, name, address, account_index, phrase_id, position, btc_xpub, btc_address, hidden, key_mismatch, name_n, name_auto, watch FROM wallets WHERE group_id = $groupId ORDER BY position, id",
            null,
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    WalletEntry(
                        id = c.getLong(0),
                        name = if (c.isNull(1)) WalletRules.defaultNumberedName(if (c.isNull(3)) null else c.getInt(3)) else c.getString(1),
                        address = if (c.isNull(2)) null else c.getString(2),
                        accountIndex = if (c.isNull(3)) null else c.getInt(3),
                        groupAddress = if (c.isNull(4)) null else c.getString(4),
                        position = if (c.isNull(5)) c.getLong(0) else c.getLong(5),
                        btcXpub = if (c.isNull(6)) null else c.getString(6),
                        btcAddress = if (c.isNull(7)) null else c.getString(7),
                        groupId = groupId,
                        hidden = c.getInt(8) != 0,
                        keyMismatch = c.getInt(9) != 0,
                        nameN = WalletRules.accountN(if (c.isNull(1)) null else c.getString(1), if (c.isNull(10)) null else c.getInt(10), if (c.isNull(3)) null else c.getInt(3)),
                        gen = store.generation,
                        nameAuto = !c.isNull(1) && c.getInt(11) != 0,
                        watch = c.getInt(12) != 0,
                    ),
                )
            }
        }

    private fun fundedOf(db: SQLiteDatabase, groupId: Long): Set<Int> {
        val groupAddress = db.rawQuery("SELECT phrase_id FROM wallet_group WHERE id = $groupId", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
            ?: return emptySet()
        return db.rawQuery("SELECT idx FROM phrase_scan WHERE phrase_id = ? COLLATE NOCASE", arrayOf(groupAddress)).use { c -> buildSet { while (c.moveToNext()) add(c.getInt(0)) } }
    }

    internal companion object {
        fun readGroups(db: SQLiteDatabase): List<WalletGroup> =
            db.rawQuery(
                "SELECT g.id, g.name, g.phrase_id, g.position, g.kind, g.backup_owed, g.backup_reminded, g.scan_owed, g.name_n, t.chain, t.kind, t.value FROM wallet_group g " +
                    "LEFT JOIN watch_target t ON t.group_id = g.id AND t.chain = (SELECT MIN(chain) FROM watch_target x WHERE x.group_id = g.id) ORDER BY g.position, g.id",
                null,
            ).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val nameN = WalletRules.readN(WalletRules.NameKind.WALLET, c.getString(1), if (c.isNull(8)) null else c.getInt(8))
                        val target = if (c.isNull(9)) null else ChainKind.entries.firstOrNull { it.name == c.getString(9) }?.let { WatchTarget(it, c.getString(10) == TARGET_ACCOUNT_KEY, c.getString(11)) }
                        add(WalletGroup(c.getLong(0), c.getString(1), if (c.isNull(2)) null else c.getString(2), c.getLong(3), c.getString(4), c.getInt(5) != 0, c.getInt(6) != 0, c.getInt(7) != 0, nameN, target))
                    }
                }
            }

        const val TARGET_ADDRESS = "address"
        const val TARGET_ACCOUNT_KEY = "account_key"

        private val CACHE_COLUMN = mapOf(ChainKind.ETH to "address", ChainKind.BTC to "btc_xpub")
    }
}
