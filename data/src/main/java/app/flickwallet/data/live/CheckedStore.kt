package app.flickwallet.data.live

import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import app.flickwallet.data.store.Table
import app.flickwallet.data.sync.BatchVerification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.WalletRepository

import app.flickwallet.data.sync.BatchMailbox
class CheckedStore {
    private val display = Mutex()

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

    @JvmSynthetic internal suspend fun accept(credit: BatchVerification.Credit, ms: Long, mailbox: BatchMailbox): Set<Long> {
        val repos = credit.take().map { (id, target) ->
            check(target is WalletRepository && id == target.walletId)
            target
        }
        return record(repos, ms).also { mailbox.checked(it, ms) }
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

    private suspend fun record(repos: List<WalletRepository>, ms: Long): Set<Long> = display.withLock {
        val store = repos.firstOrNull()?.checkStorage ?: return@withLock emptySet()
        require(repos.all { it.belongsTo(store) })
        val ids = store.write(setOf(Table.WALLET_META), repos.singleOrNull()?.walletId) { db ->
            repos.filter { it.presentForCheck(db) }.onEach { persist(db, it, ms) }.map { it.walletId }.toSet()
        }
        publish(ids, ms)
        ids
    }

    fun forget(walletId: Long) {
        _times.update { it - walletId }
        _shown.update { it - walletId }
    }

    companion object {
        const val META_CHECKED = "last_checked_ms"

        const val FRESH_MS = StatusTimes.STALE_MS

        const val REFRESH_BOUND_MS = 60_000L

        const val SKIP_REFRESH_MS = 30_000L

        fun isFresh(checkedMs: Long?, nowMs: Long): Boolean = !StatusTimes.stale(checkedMs, nowMs)

        fun silentRefreshDue(readMs: Long?, nowMs: Long): Boolean = readMs == null || nowMs - readMs !in 0 until SKIP_REFRESH_MS

        private fun query(db: SQLiteDatabase): Map<Long, Long> =
            db.rawQuery(
                "SELECT m.wallet_id, m.value FROM wallet_meta m JOIN wallets w ON w.id = m.wallet_id AND w.address = m.address WHERE m.key = ?",
                arrayOf(META_CHECKED),
            ).use { c -> buildMap { while (c.moveToNext()) c.getString(1).toLongOrNull()?.let { put(c.getLong(0), it) } } }
    }
}
