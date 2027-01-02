package app.flickwallet.data.sync

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext
import app.flickwallet.data.net.NetFailure
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.WalletEntry

import app.flickwallet.data.assembly.ReadInstallation
internal interface StoredBalance : BalanceObservation {
    suspend fun save(turn: CommitTurn)
}

internal suspend fun Store.commit(balance: StoredBalance): Disposition = withContext(dispatcher) { balance.order.commit(balance) }

internal suspend fun Store.commit(read: ReadOrder, id: Long, at: Long, write: suspend (CommitTurn) -> Unit): Disposition =
    commit(object : StoredBalance {
        override val order = read
        override val walletId = id
        override val height = at
        override suspend fun save(turn: CommitTurn) = write(turn)
    })

internal fun registerReads(
    installation: ReadInstallation,
    scope: CoroutineScope, clock: Clock, reader: WalletReader, entries: suspend () -> List<WalletEntry>,
    driver: SyncDriver, counters: SyncCounters, ticks: AtomicLong,
): ReadMailbox {
    val bridge = object : ReadBridge {
        override val noKeyError get() = reader.noKeyError
        override val visibleMs get() = ReadCadence.SKIP_REFRESH_MS
        override val otherMs get() = ReadCadence.OTHER_ACCOUNT_MS
        override val backoffFirstMs get() = ReadCadence.BACKOFF_FIRST_MS
        override val backoffMaxMs get() = ReadCadence.BACKOFF_MAX_MS
        override suspend fun resolve(id: Long): ResolvedRead? {
            val entry = entries().firstOrNull { it.id == id } ?: return null
            if (entry.watch && !reader.reads(entry)) return null
            return object : ResolvedRead {
                override suspend fun available() = reader.reads(entry)
                override suspend fun read() = reader.sync(entry)
            }
        }
        override fun retired(id: Long) = reader.retired(id)
        override fun failure(error: Throwable) = when (error) {
            is NetFailure.RateLimited -> ReadFailure.RATE_LIMITED
            is app.flickwallet.data.btc.BtcIndexerException -> if (BtcChainSync.isRateLimit(error)) ReadFailure.RATE_LIMITED else ReadFailure.OTHER
            is NetFailure.Timeout -> ReadFailure.TIMEOUT
            else -> ReadFailure.OTHER
        }
        override fun schedule(id: Long, priority: Priority, sequence: Long, body: suspend () -> Any?): kotlinx.coroutines.Deferred<Any?> {
            driver.start()
            return driver.submit(JobSpec(JobKey(reader.jobKind, id.toString()), priority, intentId = sequence), body)
        }
        override suspend fun awaitIdle() = driver.awaitIdle()
        override suspend fun persist(turn: CommitTurn) = (turn.observation as StoredBalance).save(turn)
    }
    return installation.bind(scope, clock, bridge, counters, ticks)
}

internal object ReadCadence {
    const val BACKOFF_FIRST_MS = 60_000L
    const val BACKOFF_MAX_MS = 15 * 60_000L
    const val SKIP_REFRESH_MS = 30_000L
    const val OTHER_ACCOUNT_MS = 10 * 60_000L
}
