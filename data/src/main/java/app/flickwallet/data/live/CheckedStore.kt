package app.flickwallet.data.live

import android.database.sqlite.SQLiteDatabase
import app.flickwallet.data.assembly.SQLiteWriter
import app.flickwallet.data.store.Table
import app.flickwallet.data.sync.BatchMailbox
import app.flickwallet.data.sync.CommitTurn
import app.flickwallet.data.sync.Disposition
import app.flickwallet.data.sync.ReadOrder
import app.flickwallet.data.sync.commit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.WalletRepository

class CheckedStore {
    private val _times = MutableStateFlow<Map<Long, Long>>(emptyMap())
    val times: StateFlow<Map<Long, Long>> = _times

    private val _shown = MutableStateFlow<Map<Long, Long>>(emptyMap())

    val shown: StateFlow<Map<Long, Long>> = _shown

    private fun noteShown(ids: Collection<Long>) {
        if (ids.isNotEmpty()) _shown.update { m -> m + ids.associateWith { (m[it] ?: 0L) + 1 } }
    }

    private val _ready = MutableStateFlow(false)

    val ready: StateFlow<Boolean> = _ready

    val loaded: Boolean get() = _ready.value

    class Startup private constructor(internal val times: Map<Long, Long>) {
        companion object {
            fun fromStore(db: SQLiteDatabase) = Startup(query(db))
            fun empty() = Startup(emptyMap())
        }
    }

    @Synchronized fun seed(snapshot: Startup) {
        if (loaded) return
        val values = snapshot.times
        _times.update { values + it }
        _ready.value = true
    }

    suspend fun loadFrom(store: Store) {
        if (loaded) return
        seed(store.checkedTimes())
    }

    private suspend fun record(repo: WalletRepository, ms: Long, turn: CommitTurn?): SQLiteWriter.Effect {
        val effect = repo.checkStorage.write<SQLiteWriter.Effect>(setOf(Table.WALLET_META), repo.walletId, null, turn) { db ->
            if (!repo.presentForCheck(db)) Retired else Written.also { persist(db, repo, ms) }
        }
        if (effect === Written) publish(setOf(repo.walletId), ms)
        return effect
    }

    @JvmSynthetic internal suspend fun commit(order: ReadOrder, repo: WalletRepository, height: Long, ms: Long) =
        repo.checkStorage.commit(order, repo.walletId, height) { turn -> record(repo, ms, turn) } == Disposition.WRITTEN

    private object Written : SQLiteWriter.Effect {
        override val disposition = Disposition.WRITTEN
        override val predecessor: Long? = null
    }

    private object Retired : SQLiteWriter.Effect {
        override val disposition = Disposition.RETIRED
        override val predecessor: Long? = null
    }

    private fun persist(db: SQLiteDatabase, repo: WalletRepository, ms: Long) {
        val args = arrayOf(repo.walletId.toString(), repo.address, META_CHECKED)
        db.execSQL("INSERT OR REPLACE INTO wallet_meta(wallet_id,address,key,value) VALUES(?,?,?,?)", args + ms.toString())
        db.rawQuery("SELECT value FROM wallet_meta WHERE wallet_id=? AND address=? AND key=?", args).use {
            check(it.moveToFirst() && it.getString(0) == ms.toString())
        }
    }

    private fun publish(ids: Set<Long>, ms: Long) {
        if (ids.isEmpty()) return
        _times.update { it + ids.associateWith { ms } }
        noteShown(ids)
    }

    fun forget(walletId: Long) {
        _times.update { it - walletId }
        _shown.update { it - walletId }
    }

    companion object {
        const val META_CHECKED = "last_checked_ms"

        const val FRESH_MS = StatusTimes.STALE_MS

        const val REFRESH_BOUND_MS = 60_000L

        fun isFresh(checkedMs: Long?, nowMs: Long): Boolean = !StatusTimes.stale(checkedMs, nowMs)

        private fun query(db: SQLiteDatabase): Map<Long, Long> =
            db.rawQuery(
                "SELECT m.wallet_id, m.value FROM wallet_meta m JOIN wallets w ON w.id = m.wallet_id AND w.address = m.address WHERE m.key = ?",
                arrayOf(META_CHECKED),
            ).use { c -> buildMap { while (c.moveToNext()) c.getString(1).toLongOrNull()?.let { put(c.getLong(0), it) } } }
    }
}
