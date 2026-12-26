package app.flickwallet.data.assembly

import app.flickwallet.sync.history.BatchHistory
import kotlinx.coroutines.ensureActive
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.flickwallet.sync.history.WindowDelta
import app.flickwallet.sync.history.Extent
import app.flickwallet.data.sync.BatchVerification.Projection
import app.flickwallet.data.sync.CommitTurn
import app.flickwallet.data.sync.Disposition
import app.flickwallet.proof.NativeCommit

import app.flickwallet.sync.history.HistoryDelta
class SQLiteWriter private constructor(private val helper: SQLiteOpenHelper) {
    internal companion object {
        @JvmSynthetic
        fun open(helper: SQLiteOpenHelper) = SQLiteWriter(helper)
    }

    fun installation() = ReadInstallation.issue()

    interface Effect {
        val disposition: Disposition
        val predecessor: Long?
        val history: HistoryDelta<*, *>? get() = null
    }

    private class Committed private constructor(
        override val nonce: CommitTurn,
        override val disposition: Disposition,
        override val predecessor: Long?,
        override val revision: Long,
    ) : NativeCommit {
        companion object {
            fun deliver(turn: CommitTurn, effect: Effect, revision: Long) {
                turn.afterCommit(Committed(turn, effect.disposition, effect.predecessor, revision))
            }
        }
    }

    private class BalanceCommit private constructor(
        override val nonce: Projection<*>, override val revision: Long,
        override val disposition: Disposition, override val predecessor: Long?,
    ) : NativeCommit {
        companion object {
            fun deliver(projection: Projection<*>, revision: Long, disposition: Disposition, predecessor: Long?) =
                projection.committed(BalanceCommit(projection, revision, disposition, predecessor))
        }
    }

    @JvmSynthetic fun <A : Enum<A>> balance(projection: Projection<A>, address: String, now: Long,
        removed: Boolean, requireWallet: Boolean,
    ): Disposition {
        requireResolved()
        val db = helper.readableDatabase
        val id = projection.id
        val old = mutableMapOf<String, Pair<String, Long?>>()
        var predecessor: Long? = null
        val scope = arrayOf(id.toString(), address)
        fun inspect(changed: Set<String> = emptySet()) {
            old.clear()
            db.rawQuery("SELECT asset, units, block, read_at FROM balance WHERE wallet_id=? AND address=?", scope).use { rows ->
                while (rows.moveToNext()) {
                    val name = rows.getString(0)
                    old[name] = rows.getString(1) to if (rows.isNull(2)) null else rows.getLong(2)
                    if (name in changed) {
                        val height = if (rows.isNull(2)) null else rows.getLong(2)
                        check(height == projection.block && rows.getLong(3) == now)
                    }
                    if (name == projection.native.name && !rows.isNull(2)) predecessor = rows.getLong(2)
                }
            }
        }
        inspect()
        val height = checkNotNull(projection.block)
        val changed = projection.amounts.filter { (asset, units) ->
            old[asset.name] != (units.toString() to height)
        }
        val previous = predecessor
        val disposition = when {
            removed || requireWallet && db.rawQuery("SELECT 1 FROM wallets WHERE id=?", arrayOf(id.toString())).use { !it.moveToFirst() } ->
                Disposition.RETIRED
            projection.amounts.keys.any { (old[it.name]?.second ?: -1) > height } -> Disposition.RETIRED
            changed.isEmpty() -> Disposition.RETAINED
            else -> {
                execute(null, null) { writer ->
                    for ((asset, amount) in changed) {
                        writer.execSQL("INSERT OR REPLACE INTO balance(wallet_id,address,asset,units,block,read_at) VALUES(?,?,?,?,?,?)",
                            arrayOf<Any?>(id, address, asset.name, amount.toString(), projection.block, now))
                    }
                    inspect(changed.keys.mapTo(HashSet()) { it.name })
                    check(projection.amounts.all { (asset, units) -> old[asset.name] == (units.toString() to projection.block) })
                }
                Disposition.WRITTEN
            }
        }
        BalanceCommit.deliver(projection, revision, disposition, previous)
        return disposition
    }

    private class CursorCommit private constructor(
        override val nonce: BatchHistory.Move, override val revision: Long, override val disposition: Disposition,
    ) : NativeCommit {
        override val predecessor: Long? = null
        companion object {
            fun deliver(move: BatchHistory.Move, revision: Long, result: Disposition) =
                move.committed(CursorCommit(move, revision, result))
        }
    }

    @JvmSynthetic fun moveHistory(move: BatchHistory.Move, wallet: Long, address: String,
        removed: Boolean, requireWallet: Boolean,
    ) {
        move.reserve(wallet)
        val result = execute(null, null) { db ->
            if (removed || requireWallet && db.rawQuery("SELECT 1 FROM wallets WHERE id=?", arrayOf(wallet.toString())).use { !it.moveToFirst() })
                return@execute Disposition.RETIRED
            val args = arrayOf(wallet.toString(), address)
            db.execSQL("INSERT OR REPLACE INTO wallet_meta(wallet_id,address,key,value) VALUES(?,?,'logs_scanned_to',?)",
                arrayOf<Any>(wallet, address, move.position.toString()))
            db.rawQuery("SELECT value FROM wallet_meta WHERE wallet_id=? AND address=? AND key='logs_scanned_to'", args).use {
                check(it.moveToFirst() && it.getString(0) == move.position.toString())
            }
            Disposition.WRITTEN
        }
        CursorCommit.deliver(move, revision, result)
    }

    private class WindowCommit private constructor(
        override val nonce: WindowDelta<*>, override val revision: Long,
    ) : NativeCommit {
        override val disposition = Disposition.WRITTEN
        override val predecessor: Long? = null

        companion object {
            fun deliver(window: WindowDelta<*>, revision: Long) = window.afterCommit(WindowCommit(window, revision))
        }
    }

    private class PageCommit private constructor(
        override val nonce: HistoryDelta<*, *>,
        override val revision: Long,
    ) : NativeCommit {
        override val disposition = Disposition.WRITTEN
        override val predecessor: Long? = null
        companion object {
            fun deliver(effect: Effect, revision: Long) {
                val delta = effect.history ?: return
                check(effect.disposition == Disposition.WRITTEN)
                delta.committed(PageCommit(delta, revision))
            }
        }
    }

    private var unresolved: Throwable? = null

    fun requireResolved() {
        unresolved?.let { throw IllegalStateException("unresolved transaction", it) }
    }

    private var witnessDatabase: SQLiteDatabase? = null

    private fun prepareWriter(db: SQLiteDatabase) {
        if (db === witnessDatabase) return
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS sync_turn (id INTEGER PRIMARY KEY, turn INTEGER NOT NULL)")
        witnessDatabase = db
    }

    private fun rollback(db: SQLiteDatabase, witness: Long) {
        try {
            db.execSQL("INSERT OR ROLLBACK INTO temp.sync_turn SELECT id, turn FROM temp.sync_turn WHERE id=1 AND turn=?",
                arrayOf<Any>(witness))
            error("missing transaction witness")
        } catch (_: android.database.sqlite.SQLiteConstraintException) {
            check(db.delete("temp.sync_turn", "id=1 AND turn=?", arrayOf(witness.toString())) == 0) {
                "transaction witness survived rollback"
            }
        }
        db.beginTransaction()
        db.endTransaction()
    }

    private fun end(db: SQLiteDatabase, witness: Long) {
        try {
            db.endTransaction()
        } catch (failure: Throwable) {
            unresolved = failure
            try {
                rollback(db, witness)
                unresolved = null
            } catch (recovery: Throwable) {
                failure.addSuppressed(recovery)
            }
            throw failure
        }
    }

    var revision = 0L
        private set

    @Volatile var writeCount = 0L
        private set

    fun <T> write(turn: CommitTurn?, block: (SQLiteDatabase) -> T): T = execute(turn, null, block = block)

    @JvmSynthetic suspend fun <E : Any> window(target: Any, delta: WindowDelta<E>, scope: (SQLiteDatabase) -> Extent,
        project: (SQLiteDatabase, WindowDelta<E>) -> Unit,
    ) {
        val context = kotlin.coroutines.coroutineContext
        execute(null, delta) { db ->
            context.ensureActive()
            delta.begin(target, scope(db))
            project(db, delta)
            val current = scope(db)
            context.ensureActive()
            delta.reserve(target, current)
        }
    }

    private fun <T> execute(turn: CommitTurn?, window: WindowDelta<*>?, block: (SQLiteDatabase) -> T): T {
        requireResolved()
        writeCount++
        val witness = writeCount
        val db = helper.writableDatabase
        prepareWriter(db)
        db.beginTransaction()
        val value = try {
            db.execSQL("INSERT OR REPLACE INTO temp.sync_turn VALUES (1, ?)", arrayOf<Any>(witness))
            block(db).also {
                if (turn != null) check(it is Effect)
                db.setTransactionSuccessful()
            }
        } finally {
            end(db, witness)
        }
        revision++
        if (turn != null) Committed.deliver(turn, value as Effect, revision)
        else if (value is Effect) PageCommit.deliver(value, revision)
        else if (window != null) WindowCommit.deliver(window, revision)
        return value
    }
}
