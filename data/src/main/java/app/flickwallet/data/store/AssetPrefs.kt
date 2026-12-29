package app.flickwallet.data.store

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class AssetPrefs(private val store: Store, private val activeId: () -> Long) {
    private val adoptLock = Mutex()
    private val writes = Mutex()

    @Volatile private var adopted = false

    fun observe(): Flow<AssetSort.Pref> = flow {
        adopt()
        emitAll(store.observe(setOf(Table.ASSET_SORT)) { db -> read(db) })
    }

    suspend fun get(): AssetSort.Pref {
        adopt()
        return store.read { db -> read(db) }
    }

    suspend fun update(change: (AssetSort.Pref) -> AssetSort.Pref): AssetSort.Pref = writes.withLock {
        adopt()
        val next = change(store.read { db -> read(db) })
        store.write(setOf(Table.ASSET_SORT)) { db -> save(db, next) }
        next
    }

    suspend fun adopt() {
        if (adopted) return
        adoptLock.withLock {
            if (adopted) return
            val legacy = store.read { db -> db.rawQuery("SELECT 1 FROM asset_sort LIMIT 1", null).use { it.moveToFirst() } }
            if (legacy) {
                val id = activeId()
                store.write(setOf(Table.ASSET_SORT)) { db ->
                    val active = db.rawQuery(
                        "SELECT mode, custom_order, hidden FROM asset_sort WHERE wallet_id = ? ORDER BY rowid DESC LIMIT 1",
                        arrayOf(id.toString()),
                    ).use { c -> if (c.moveToFirst()) parse(c.getString(0), c.str(1), c.str(2)) else null }
                    val now = stored(db)
                    when {
                        active != null -> save(db, active.copy(shown = now?.shown.orEmpty(), hideSmall = now?.hideSmall ?: false, showZero = now?.showZero ?: false))
                        now == null -> save(db, AssetSort.Pref.DEFAULT)
                    }
                    db.delete("asset_sort", null, null)
                }
            }
            adopted = true
        }
    }

    private fun read(db: SQLiteDatabase): AssetSort.Pref = stored(db) ?: AssetSort.Pref.FIRST_RUN

    private fun stored(db: SQLiteDatabase): AssetSort.Pref? =
        db.rawQuery("SELECT mode, custom_order, hidden, shown, hide_small, show_zero FROM asset_pref WHERE id = 1", null).use { c ->
            if (!c.moveToFirst()) null else AssetSort.Pref.parse(c.getString(0), c.str(1), c.str(2), c.str(3), c.getInt(4) != 0, c.getInt(5) != 0)
        }

    private fun parse(mode: String, custom: String?, hidden: String?) = AssetSort.Pref.parse(mode, custom, hidden)

    private fun android.database.Cursor.str(i: Int): String? = if (isNull(i)) null else getString(i)

    private fun save(db: SQLiteDatabase, pref: AssetSort.Pref) {
        db.insertWithOnConflict(
            "asset_pref", null,
            ContentValues().apply {
                put("id", 1)
                put("mode", pref.mode.name)
                put("custom_order", pref.custom.joinToString(",") { it.name })
                put("hidden", AssetSort.FIXED.filter { it.token in pref.hidden }.joinToString(",") { it.name })
                put("shown", AssetSort.FIXED.filter { it in pref.shown }.joinToString(",") { it.name })
                put("hide_small", if (pref.hideSmall) 1 else 0)
                put("show_zero", if (pref.showZero) 1 else 0)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }
}
