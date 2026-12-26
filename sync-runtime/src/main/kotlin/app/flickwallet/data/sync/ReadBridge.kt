package app.flickwallet.data.sync

import kotlinx.coroutines.Deferred
import app.flickwallet.sync.provider.HeightWindow
import app.flickwallet.sync.provider.ProviderSession
import app.flickwallet.proof.NativeCommit

class Target(val id: Long, val address: String?)
enum class ReadFailure { TIMEOUT, RATE_LIMITED, OTHER }

interface BalanceObservation {
    val order: ReadOrder
    val walletId: Long
    val height: Long
}

interface ReferencedBalance : BalanceObservation {
    val reference: ProviderSession.Observation<*, *>
}

class CommitTurn private constructor(private val order: ReadOrder, val observation: BalanceObservation) {
    private enum class State { OPEN, RESERVED, DELIVERED, SPENT }
    private var state = State.OPEN
    private var committed: NativeCommit? = null

    @Synchronized fun reserve() {
        check(state == State.OPEN)
        state = State.RESERVED
    }

    @JvmSynthetic
    @Synchronized fun afterCommit(proof: NativeCommit) {
        check(proof.nonce === this)
        check(state == if (proof.disposition == Disposition.RETIRED) State.OPEN else State.RESERVED)
        committed = proof
        state = State.DELIVERED
    }

    class Correction private constructor(
        private val stamp: ProviderSession.Observation<*, *>, private val from: Long, private val height: Long,
    ) {
        private var used = false
        fun applyTo(window: HeightWindow) = synchronized(window) {
            check(stamp.tracks(window) && !used)
            used = true
            if (stamp.current()) window.rebase(from, height, stamp.deadline)
        }

        internal companion object {
            @JvmSynthetic internal fun accept(turn: CommitTurn, write: ReferencedBalance,
                from: Long, revision: Long): Correction = synchronized(turn) {
                val native = checkNotNull(turn.committed)
                val stamp = write.reference
                check(turn.state == State.DELIVERED && turn.observation === write && !turn.corrected)
                check(native.disposition == Disposition.WRITTEN && native.predecessor == from && native.revision == revision)
                check(stamp.latest && from > write.height)
                turn.corrected = true
                Correction(stamp, from, write.height)
            }
        }
    }

    private var corrected = false
    fun correction(write: ReferencedBalance, from: Long, revision: Long) =
        Correction.accept(this, write, from, revision)

    @JvmSynthetic
    @Synchronized internal fun consume(): NativeCommit {
        check(state == State.DELIVERED)
        state = State.SPENT
        return checkNotNull(committed).also { committed = null }
    }

    internal companion object {
        @JvmSynthetic
        fun issue(order: ReadOrder, observation: BalanceObservation) = CommitTurn(order, observation)
    }
}

interface ResolvedRead {
    suspend fun available(): Boolean
    suspend fun read(): Long?
}

interface ReadBridge {
    val noKeyError: String
    val visibleMs: Long
    val otherMs: Long
    val backoffFirstMs: Long
    val backoffMaxMs: Long
    suspend fun resolve(id: Long): ResolvedRead?
    fun retired(id: Long)
    fun failure(error: Throwable): ReadFailure
    fun schedule(id: Long, priority: Priority, sequence: Long, body: suspend () -> Any?): Deferred<Any?>
    suspend fun awaitIdle()
    suspend fun persist(turn: CommitTurn)
}
