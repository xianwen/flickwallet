package app.flickwallet.data.history

import app.flickwallet.sync.history.BatchHistory
import kotlinx.coroutines.delay
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.store.WalletRepository

class HistoryBackfill(
    private val blockscout: HistorySync,
    private val logs: LogBackfill,
    private val repo: WalletRepository,
    private val clock: Clock = Clock.System,
    private val pauseMs: Long = 0,
) {
    data class State(
        val complete: Boolean,
        val checkedBackToMs: Long?,
        val checkedBackToBlock: Long?,
        val fetched: Long,
        val total: Long?,
        val fallback: Boolean,
        val lastError: String?,
        val retryAtMs: Long?,
        val fraction: Float?,
    )

    @Volatile private var completed = false

    suspend fun isComplete(): Boolean {
        if (completed) return true
        if (repo.meta(META_COMPLETE) == "1") completed = true
        return completed
    }

    suspend fun markComplete() {
        repo.putMeta(META_COMPLETE, "1")
        completed = true
    }

    suspend fun fetchNewest(stream: String): FirstResult = if (isComplete()) FirstResult.Done else blockscout.fetchNewest(stream)

    suspend fun olderStreams(): List<String> = when {
        isComplete() -> emptyList()
        else -> blockscout.olderStreams().ifEmpty { if (blockscout.isDone()) blockscout.streamKeys.take(1) else emptyList() }
    }

    suspend fun older(stream: String): FirstResult = blockscout.older(stream).also { if (blockscout.isDone()) markComplete() }

    suspend fun pendingStreams(extra: Boolean? = null): List<String> = if (isComplete()) emptyList() else blockscout.pendingStreams(extra)

    suspend fun requestCatchUp() {
        val fresh = catchUpStreams().isEmpty()
        blockscout.requestCatchUp()
        if (fresh) armFor(gapId())
    }

    private suspend fun gapId(): String = hole()?.let { "${repo.gapBlockscoutFrom() ?: it.first}:${it.last}" } ?: ""

    private suspend fun armFor(id: String) = repo.putMeta(META_CATCH_GAP, id)

    private suspend fun rearmForGap() {
        val id = gapId()
        if (id.isEmpty() || catchUpStreams().isEmpty() || repo.meta(META_CATCH_GAP) == id) return
        blockscout.restartCatchUp()
        armFor(id)
    }

    suspend fun catchUpStreams(): List<String> = blockscout.catchUpStreams()

    suspend fun catchUp(stream: String): FirstResult = blockscout.catchUp(stream, deepTarget())

    suspend fun caughtAtMs(): Long? = repo.meta(META_CAUGHT_AT)?.toLongOrNull()

    private val gate: HostGate get() = blockscout.gate

    val gateKey: String = "${repo.walletId}/"

    private fun catchGateKey(stream: String) = "${gateKey}catch/$stream"
    private val holeGateKey get() = "${gateKey}hole"

    @Volatile private var rateLimitedInARow = 0

    suspend fun catchUpErrors(): Map<String, HistorySync.CatchError> = blockscout.catchUpErrors()

    suspend fun catchUpFailure(): HistoryFailure? {
        val streams = catchUpStreams()
        if (streams.isEmpty()) return null
        val errors = catchUpErrors()
        if (!streams.all { it in errors }) return null
        return errors.getValue(streams.first()).why
    }

    suspend fun runnableCatchUp(): List<String> {
        val streams = catchUpStreams()
        if (streams.isEmpty()) return streams
        val errors = catchUpErrors()
        return streams.filter { it !in errors || (gate.retrying && gate.due(catchGateKey(it))) }
    }

    fun retryAtMs(): Long? = gate.nextRetryAtMs(gateKey)

    fun catchRetryAtMs(): Long? = gate.nextRetryAtMs("${gateKey}catch/")

    suspend fun runnable(): Boolean =
        fallbackDue() || runnableCatchUp().isNotEmpty() ||
            (hole() != null && ((repo.gapLogsRead() && repo.gapBlockscoutRead()) ||
                (catchUpStreams().isEmpty() && !repo.gapBlockscoutRead()) ||
                (!repo.gapLogsRead() && gate.due(holeGateKey)))) ||
            (recheck() && catchUpStreams().isEmpty())

    @Volatile private var legacyCleared = false

    private suspend fun clearLegacyWait() {
        if (legacyCleared) return
        legacyCleared = true
        if (repo.meta(META_CATCH_RETRY_AT) != null) repo.deleteMeta(META_CATCH_RETRY_AT)
    }

    private suspend fun deepTarget(): Long? {
        val gap = hole()
        val recheck = gap == null && recheck()
        return BatchHistory.depth(gap, if (gap == null) null else repo.gapBlockscoutFrom(),
            recheck, if (recheck) repo.oldestStoredBlock() else null)
    }

    suspend fun hole(): LongRange? = repo.unreadBlocks()

    suspend fun recheck(): Boolean = repo.meta(META_RECHECK) == "1"

    suspend fun outstanding(): Boolean =
        !isComplete() || recheck() || hole() != null || catchUpStreams().isNotEmpty()

    suspend fun step(deadlineMs: Long, stop: () -> Boolean = { false }): State {
        clearLegacyWait()
        if (catchUpStreams().isEmpty() && ((hole() != null && !repo.gapBlockscoutRead()) || recheck())) requestCatchUp()
        rearmForGap()
        val caught = catchUpPass(deadlineMs, stop)
        if (!stop() && clock.nowMs() < deadlineMs && fallbackDue()) {
            repo.putMeta(META_FALLBACK, "1")
            if (orFalse { logs.run(deadlineMs, stop) }) markComplete()
        }
        if (hole() != null && !repo.gapLogsRead() && !stop() && clock.nowMs() < deadlineMs && gate.due(holeGateKey))
            fillHoleWithLogs(deadlineMs, stop)
        closeGapIfCovered()
        if (caught) finishCatchUp()
        return state()
    }

    suspend fun catchUpStep(
        deadlineMs: Long, stop: () -> Boolean = { false }, afterPage: suspend () -> Boolean = { true },
    ): State {
        clearLegacyWait()
        if (runnableCatchUp().isNotEmpty()) {
            rearmForGap()
            if (catchUpPass(deadlineMs, stop, afterPage)) finishCatchUp()
        }
        return state()
    }

    private suspend fun catchUpPass(
        deadlineMs: Long, stop: () -> Boolean, afterPage: suspend () -> Boolean = { true },
    ): Boolean {
        if (catchUpStreams().isEmpty()) return false
        var ok = true
        var sent = 0
        blockscout.clearCapped()
        val deep = deepTarget()
        val forGap = hole()
        val failedNow = HashSet<String>()
        while (!stop() && clock.nowMs() < deadlineMs) {
            val stream = runnableCatchUp().firstOrNull { it !in failedNow } ?: break
            if (sent > 0) delay(pauseMs)
            sent++
            val r = blockscout.catchUp(stream, deep)
            if (r is FirstResult.Failed && r.retryAfterMs != null) {
                ok = false
                if (r.failure == HistoryFailure.RateLimited) repo.putMeta(HistorySync.META_RETRY_AT, (clock.nowMs() + r.retryAfterMs).toString())
                if (!r.sent) sent--
                if (r.sent && ++rateLimitedInARow >= RATE_LIMITED_PASSES) {
                    rateLimitedInARow = 0
                    blockscout.failCatchUp(catchUpStreams(), r.failure)
                }
                break
            }
            rateLimitedInARow = 0
            if (r is FirstResult.Failed) {
                ok = false
                failedNow += stream
                gate.failed(catchGateKey(stream), r.failure)
            } else {
                gate.succeeded(catchGateKey(stream))
            }
            if (!afterPage()) break
        }
        val done = ok && catchUpStreams().isEmpty()
        if (sent > 0) repo.noteBlockscoutPass(failed = !ok)
        if (BatchHistory.indexed(done, blockscout.lastCapped, forGap, hole(),
                repo.meta(META_CATCH_GAP) == gapId())) {
            repo.markGapBlockscoutRead(checkNotNull(forGap))
            closeGapIfCovered()
        }
        return done
    }

    private suspend fun closeGapIfCovered() {
        if (hole() == null || !repo.closeCoveredGap(clock.nowMs())) return
        gate.succeeded(holeGateKey)
    }

    private suspend fun finishCatchUp() {
        if (recheck()) repo.deleteMeta(META_RECHECK)
        if (isComplete()) runCatching { blockscout.resolveBalanceRows() }
        if (blockscout.lastCapped && hole() == null) repo.putMeta(META_CAUGHT_AT, clock.nowMs().toString())
    }

    private suspend fun fillHoleWithLogs(deadlineMs: Long, stop: () -> Boolean) {
        val hole = hole() ?: return
        var expected = hole
        if (orFalse { logs.runRange(hole.first, hole.last, deadlineMs, stop) { start ->
                repo.coveredWindow(expected, start)
                expected = hole.first..start - 1
            } }) {
            gate.succeeded(holeGateKey)
        } else {
            gate.failed(holeGateKey, HistoryFailure.Unexpected)
        }
    }

    private suspend fun orFalse(block: suspend () -> Boolean): Boolean = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    suspend fun state(): State {
        val p = blockscout.progress()
        val fallback = repo.meta(META_FALLBACK) == "1"
        val top = logs.top()
        val low = logs.low()
        val fraction = when {
            isComplete() -> 1f
            fallback && top != null && low != null && top > logs.floor() ->
                ((top - low + 1).toFloat() / (top - logs.floor() + 1)).coerceIn(0f, 0.99f)
            p.total != null && p.total > 0 -> (p.fetched.toFloat() / p.total).coerceIn(0f, 0.99f)
            else -> null
        }
        return State(
            complete = isComplete(),
            checkedBackToMs = p.checkedBackToMs,
            checkedBackToBlock = if (repo.meta(META_FALLBACK) == "1") logs.low() else null,
            fetched = p.fetched,
            total = p.total,
            fallback = repo.meta(META_FALLBACK) == "1",
            lastError = p.lastError,
            retryAtMs = listOfNotNull(p.retryAtMs, retryAtMs()).maxOrNull(),
            fraction = fraction,
        )
    }

    private suspend fun fallbackDue(): Boolean =
        !isComplete() && (blockscout.firstFailed() ||
            (repo.meta(HistorySync.META_RETRY_AT)?.toLongOrNull() ?: 0) > clock.nowMs())

    companion object {
        const val META_COMPLETE = "hist_complete"
        const val META_FALLBACK = "hist_fallback"

        const val META_RECHECK = "hist_recheck"

        const val META_CATCH_RETRY_AT = "hist_catch_retry_at"

        const val META_CATCH_GAP = "hist_catch_gap"

        const val RATE_LIMITED_PASSES = 3

        const val UNREACHABLE_PASSES = 3

        const val META_CAUGHT_AT = "hist_caught_at"
    }
}
