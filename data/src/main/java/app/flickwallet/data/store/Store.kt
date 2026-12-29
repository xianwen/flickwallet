package app.flickwallet.data.store

import app.flickwallet.sync.history.BatchHistory
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.withContext
import app.flickwallet.data.sync.ReadOrder
import app.flickwallet.data.sync.BatchVerification.Projection
import app.flickwallet.data.sync.CommitTurn
import app.flickwallet.data.sync.Disposition
import app.flickwallet.data.assembly.SQLiteWriter.Effect

import app.flickwallet.data.assembly.ReadInstallation
import app.flickwallet.data.assembly.SQLiteWriter
import app.flickwallet.data.assembly.StoreApplication
import app.flickwallet.data.live.CheckedStore
import app.flickwallet.data.model.TronNetwork
import app.flickwallet.data.net.ResumeGrace
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.sync.TronChainSync
import app.flickwallet.sync.SessionDrain
import app.flickwallet.time.Outstanding
class Store private constructor(
    private val helper: SQLiteOpenHelper,
    private val writer: SQLiteWriter,
    @PublishedApi internal val dispatcher: CoroutineDispatcher,
    private val context: Context? = null,
    private val name: String? = null,
    private val predecessor: (suspend () -> Unit)? = null,
) {
    class Wait<out T> private constructor(private val result: SessionDrain.Observation<out T>) {
        val isCompleted get() = result.isCompleted
        suspend fun await(): T = result.await()

        internal companion object {
            fun <T> observe(result: SessionDrain.Observation<T>) = Wait(result)
        }
    }

    class Session internal constructor(
        launch: Launch,
        parent: kotlinx.coroutines.Job,
        clock: Clock,
        stopEngines: () -> Unit,
        idle: suspend () -> Unit,
        io: kotlinx.coroutines.CoroutineScope,
        boundMs: Long,
    ) {
        private val store = launch.store
        private val drain = object : SessionDrain(parent, clock, io, boundMs) {
            override suspend fun <T> lease(name: String, block: suspend () -> T) = store.operation(name, block)
            override fun stopAdmission() = store.stopAdmission()
            override fun stop() = stopEngines()
            override suspend fun awaitIdle() = idle()
            override fun outstandingLeases() = store.outstandingLeases
            override suspend fun awaitDrained() = store.awaitDrained()
            override fun closePhysical() = store.close()
            override fun onDeferred(owners: Outstanding) {
                android.util.Log.w("SessionDrain", "Deferred store close: $owners")
            }
            override fun onFailure(failure: Throwable) {
                android.util.Log.e("SessionDrain", "Store drain failed", failure)
            }
        }
        val closed = Wait.observe(drain.closed)
        val reported = Wait.observe(drain.reported)
        fun beginClose() = drain.beginClose()
        suspend fun <T> operation(name: String, block: suspend () -> T) = drain.operation(name, block)
    }

    private var activeSession: Session? = null

    @Synchronized fun session(
        launch: Launch,
        parent: kotlinx.coroutines.Job,
        clock: Clock,
        stop: () -> Unit,
        awaitIdle: suspend () -> Unit,
        io: kotlinx.coroutines.CoroutineScope,
        boundMs: Long,
    ): Session {
        check(launch.store === this && activeSession == null && !closed.get())
        return Session(launch, parent, clock, stop, awaitIdle, io, boundMs).also { activeSession = it }
    }

    private data class Change(val tables: Set<Table>, val wallet: Long?)

    private val changes = MutableSharedFlow<Change>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private var tronSession: TronChainSync? = null

    @Synchronized fun tron(launch: Launch, net: TronNetwork, scope: kotlinx.coroutines.CoroutineScope,
        clock: Clock, grace: ResumeGrace): TronChainSync {
        check(launch.store === this && !closed.get())
        return tronSession ?: TronChainSync.create(this, writer.installation(), net, scope, clock, grace).also { tronSession = it }
    }

    @Synchronized internal fun installation(launch: Launch): ReadInstallation {
        check(launch.store === this && !closed.get())
        return writer.installation()
    }

    private val leases = linkedMapOf<Long, String>()
    private var nextLease = 0L
    private var closing = false
    private val drained = CompletableDeferred<Unit>()
    private val closed = java.util.concurrent.atomic.AtomicBoolean()
    val callsForTest: Int get() = synchronized(leases) { leases.size }
    val outstandingLeases: List<String> get() = synchronized(leases) { leases.values.toList() }

    private class Operation private constructor(val db: Store, val id: Long) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
        companion object Key : kotlin.coroutines.CoroutineContext.Key<Operation> {
            suspend fun <T> admit(db: Store, name: String, block: suspend () -> T): T =
                db.counted("operation/$name") { id -> withContext(Operation(db, id)) { block() } }
        }
    }

    suspend fun <T> operation(name: String, block: suspend () -> T): T {
        val current = kotlin.coroutines.coroutineContext[Operation]
        if (current?.db === this && synchronized(leases) { current.id in leases }) return block()
        return Operation.admit(this, name, block)
    }

    private suspend inline fun <T> counted(kind: String, block: (Long) -> T): T {
        val caller = kotlin.coroutines.coroutineContext
        val id = synchronized(leases) {
            val permit = caller[Operation]
            if (closing && !(permit?.db === this && permit.id in leases)) {
                caller.ensureActive()
                error("store closed")
            }
            val id = ++nextLease
            leases[id] = "$kind#$id"
            id
        }
        try {
            predecessor?.invoke()
            return block(id)
        } finally {
            val last = synchronized(leases) { leases.remove(id); closing && leases.isEmpty() }
            if (last) drained.complete(Unit)
        }
    }

    internal suspend fun anchors(keyed: Boolean): List<String> = read { sql ->
        val accounts = if (keyed) """JOIN account_key k ON k.group_id = w.group_id
            AND k.account_index = w.account_index AND k.chain = 'TRON' AND k.address = m.address""" else ""
        sql.rawQuery("SELECT m.value FROM wallet_meta m JOIN wallets w ON w.id = m.wallet_id $accounts WHERE m.key = ?",
            arrayOf(WalletRepository.META_TRON_HEAD)).use { cursor ->
            buildList { while (cursor.moveToNext()) cursor.getString(0)?.let(::add) }
        }
    }

    internal suspend fun checkedTimes() = read(CheckedStore.Startup::fromStore)

    suspend fun hasTransaction(wallet: Long, row: Long): Boolean = read { db ->
        db.rawQuery("SELECT 1 FROM tx WHERE id = ? AND wallet_id = ?",
            arrayOf(row.toString(), wallet.toString())).use { it.moveToFirst() }
    }

    fun priceChanges(): Flow<Unit> = observe(setOf(Table.PRICE)) { }
    fun transactionChanges(): Flow<Unit> = observe(setOf(Table.TX)) { }

    @JvmSynthetic
    internal suspend fun <T> read(block: (SQLiteDatabase) -> T): T = counted("read") {
        withContext(dispatcher) {
            writer.requireResolved()
            block(helper.readableDatabase)
        }
    }

    internal val committedRevision get() = writer.revision
    val writeCount get() = writer.writeCount

    @Volatile var generation = 0L
        private set

    @JvmSynthetic
    internal suspend fun moveHistory(move: BatchHistory.Move, repo: WalletRepository,
        requireWallet: Boolean,
    ) = counted("history cursor") {
        withContext(dispatcher) {
            writer.moveHistory(move, repo.walletId, repo.address, repo.removed, requireWallet)
            changes.tryEmit(Change(setOf(Table.WALLET_META), repo.walletId))
        }
    }

    @JvmSynthetic
    internal suspend fun <A : Enum<A>> project(projection: Projection<A>, repo: WalletRepository, now: Long,
        requireWallet: Boolean,
    ) = counted("balance") {
        withContext(dispatcher) {
            val outcome = writer.balance(projection, repo.address, now, repo.removed, requireWallet)
            if (outcome == Disposition.WRITTEN)
                changes.tryEmit(Change(setOf(Table.BALANCE), projection.id))
        }
    }

    @JvmSynthetic
    internal suspend fun <T> write(tables: Set<Table>, wallet: Long? = null, block: (SQLiteDatabase) -> T): T =
        write(tables, wallet, null, block = block)

    @JvmSynthetic
    internal suspend fun <T> write(tables: Set<Table>, wallet: Long?, beforeCommit: (() -> Unit)?, turn: CommitTurn? = null, block: (SQLiteDatabase) -> T): T {
        val result = counted("write") {
            withContext(dispatcher) {
                val order = coroutineContext[ReadOrder]
                if (order?.current() == false) throw CancellationException("retired wallet")
                writer.write(turn) { db ->
                    block(db).also {
                        if (order?.current() == false) throw CancellationException("retired wallet")
                        if ((it as? Effect)?.disposition != Disposition.RETIRED) {
                            beforeCommit?.invoke()
                            turn?.reserve()
                        }
                    }
                }
            }
        }
        if (((result as? Effect)?.disposition ?: Disposition.WRITTEN) == Disposition.WRITTEN) changes.tryEmit(Change(tables, wallet))
        return result
    }

    fun announce(tables: Set<Table>, wallet: Long? = null) {
        changes.tryEmit(Change(tables, wallet))
    }

    @JvmSynthetic
    internal fun <T> observe(tables: Set<Table>, query: (SQLiteDatabase) -> T): Flow<T> = observe(tables, null, query)

    @JvmSynthetic
    internal fun <T> observe(tables: Set<Table>, wallet: Long?, query: (SQLiteDatabase) -> T): Flow<T> =
        changes.onSubscription { emit(Change(tables, null)) }
            .filter { ch -> ch.tables.any { it in tables } && (wallet == null || ch.wallet == null || ch.wallet == wallet) }
            .map { read(query) }

    suspend fun wipe() = counted("wipe") {
        withContext(dispatcher) {
            writer.requireResolved()
            if (context != null && name != null) {
                helper.close()
                context.deleteDatabase(name)
                val db = context.getDatabasePath(name)
                val left = listOf("", "-wal", "-shm", "-journal").filter { java.io.File(db.path + it).exists() }
                if (left.isNotEmpty()) throw java.io.IOException("database not deleted (${left.size} file(s) left)")
            } else {
                val db = helper.writableDatabase
                db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata'", null)
                    .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                    .forEach { db.delete(it, null, null) }
            }
            generation++
        }
        changes.tryEmit(Change(Table.entries.toSet(), null))
        Unit
    }

    @JvmSynthetic
    internal fun stopAdmission() {
        val empty = synchronized(leases) { closing = true; leases.isEmpty() }
        if (empty) drained.complete(Unit)
    }

    @JvmSynthetic
    internal suspend fun awaitDrained() {
        predecessor?.invoke()
        drained.await()
    }

    @JvmSynthetic
    internal fun close() {
        stopAdmission()
        drained.invokeOnCompletion { if (closed.compareAndSet(false, true)) helper.close() }
    }

    companion object {
        const val NAME = "flick.db"
    }

    class Launch private constructor(val store: Store) {
        abstract class Root : StoreApplication() {
            private val startLock = Any()
            private var latest: Store? = null

            protected fun startStore(): Launch = synchronized(startLock) {
                check(applicationContext === this)
                val previous = latest?.let { old ->
                    check(synchronized(old.leases) { old.closing })
                    checkNotNull(old.activeSession).closed
                }
                val helper = Helper(this, NAME)
                val store = Store(helper, openWriter(helper), Dispatchers.IO.limitedParallelism(1), this, NAME,
                    previous?.let { it::await })
                latest = store
                Launch(store)
            }
        }
    }

    private class Helper(context: Context, name: String?) : SQLiteOpenHelper(context, name, null, Schema.VERSION) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.enableWriteAheadLogging()
        }

        override fun onCreate(db: SQLiteDatabase) = migrate(db, 0, Schema.VERSION)

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = migrate(db, oldVersion, newVersion)

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            val hasWallets = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'wallets'", null).use { it.moveToFirst() }
            if (hasWallets) return
            val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata'", null)
                .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            tables.forEach { db.execSQL("DROP TABLE IF EXISTS \"$it\"") }
            migrate(db, 0, newVersion)
        }

        private fun migrate(db: SQLiteDatabase, from: Int, to: Int) {
            for (v in from until to) Schema.MIGRATIONS[v].forEach { Steps.execStep(db, it) }
        }
    }

    internal object Steps {
        private val addColumn = Regex("""^\s*ALTER\s+TABLE\s+(\w+)\s+ADD\s+COLUMN\s+(\w+)""", RegexOption.IGNORE_CASE)
        private val create = Regex("""^\s*CREATE\s+(?:UNIQUE\s+)?(TABLE|INDEX)\s+(\w+)""", RegexOption.IGNORE_CASE)

        private val skipIf = Regex("""^\s*--\s*skip if:\s*(.+)$""", RegexOption.MULTILINE)

        fun execStep(db: SQLiteDatabase, sql: String) {
            var sql = sql
            if (sql.trimStart().startsWith("--")) {
                val query = skipIf.find(sql)?.groupValues?.get(1) ?: error("a step comment must be a skip-if guard")
                if (db.rawQuery(query, null).use { it.moveToFirst() }) return
                sql = sql.trimStart().substringAfter('\n')
            }
            addColumn.find(sql)?.let { m ->
                val (table, column) = m.destructured
                val has = db.rawQuery("PRAGMA table_info(\"$table\")", null).use { c ->
                    var found = false
                    while (c.moveToNext()) if (c.getString(1).equals(column, ignoreCase = true)) found = true
                    found
                }
                if (has) return
            }
            create.find(sql)?.let { m ->
                val (type, name) = m.destructured
                val exists = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = ? AND name = ?", arrayOf(type.lowercase(), name)).use { it.moveToFirst() }
                if (exists) return
            }
            db.execSQL(sql)
        }
    }
}
