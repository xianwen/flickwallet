package app.flickwallet.data.history

import app.flickwallet.core.ChainKind
import app.flickwallet.sync.history.BatchHistory
import app.flickwallet.sync.provider.ArchiveWalk.Outcome
import app.flickwallet.data.rpc.isArchiveRefused
import app.flickwallet.data.rpc.isRangeLimit
import app.flickwallet.data.rpc.isRateLimit
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import app.flickwallet.data.eth.Abi
import app.flickwallet.data.eth.EthParse
import app.flickwallet.data.eth.EthReads
import app.flickwallet.data.model.Hex
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.rpc.EndpointState
import app.flickwallet.data.rpc.RpcResult
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.HistoryProgress
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.data.store.WalletRepository

import app.flickwallet.data.eth.TransferEvent
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.sync.BackfillLane
import java.security.MessageDigest
class LogBackfill(
    private val pool: BackfillLane,
    private val reads: EthReads,
    private val repo: WalletRepository,
    account: String,
    private val clock: Clock = Clock.System,
    private val reorgMargin: Long = 128,
    private val reserve: Double = 4.0,
) {
    private val me = account.lowercase()
    private val filters = reads.transferFilters(account)
    private val floor = reads.net.historyFloorBlock

    val requestsByEndpoint = ConcurrentHashMap<String, Int>()

    private data class Chunk(val from: Long, val to: Long)

    private suspend fun prog() = repo.progress(SOURCE, STREAM) ?: HistoryProgress(SOURCE, STREAM)

    suspend fun isDone(): Boolean = prog().done

    suspend fun low(): Long? = prog().lowBlock

    suspend fun top(): Long? = prog().topBlock

    fun floor(): Long = floor

    suspend fun run(deadlineMs: Long, stop: () -> Boolean = { false }): Boolean {
        val top = prog().topBlock ?: run {
            val head = Hex.quantityLong(pool.call(reads.blockNumberCall()).string)
            BatchHistory.archiveTop(head, reorgMargin).also { repo.saveProgress(HistoryProgress(SOURCE, STREAM, topBlock = it, lowBlock = it + 1), clock.nowMs()) }
        }
        val low = walk(prog().lowBlock ?: (top + 1), floor, deadlineMs, stop) { mark ->
            repo.saveProgress(HistoryProgress(SOURCE, STREAM, topBlock = top, lowBlock = mark, done = BatchHistory.archiveEnded(mark, floor)), clock.nowMs())
        }
        return BatchHistory.archiveEnded(low, floor)
    }

    suspend fun runRange(
        from: Long,
        to: Long,
        deadlineMs: Long,
        stop: () -> Boolean = { false },
        onCovered: suspend (Long) -> Unit = {},
    ): Boolean {
        if (to < from) return true
        return pool.archive.fillGap(from, to, clock, deadlineMs, stop, onCovered, ::scanRange)
    }

    private suspend fun scanRange(state: EndpointState, from: Long, to: Long): Outcome {
        count(state)
        val results = pool.read(state, filters.map { reads.logsCall(it, from, to) }, reserve)
        if (results.size != filters.size) return Outcome.FAILED
        val errors = results.filterIsInstance<RpcResult.Err>()
        if (errors.any { tooBig(it) }) return Outcome.RANGE_TOO_BIG
        if (errors.any { it.isArchiveRefused }) return Outcome.ARCHIVE_REFUSED
        if (errors.isNotEmpty() || results.any { it !is RpcResult.Ok }) return Outcome.FAILED
        val (events, unreadable) = split(results.flatMap { (it as RpcResult.Ok).value.arr })
        if (events.any { it.removed || it.blockNumber !in from..to }) return Outcome.FAILED
        if (unreadable.any { log -> EthLogSkip.removed(log) || EthLogSkip.block(log)?.let { it !in from..to } == true }) return Outcome.FAILED
        if (events.isNotEmpty()) {
            val times = blockTimes(events) { blocks ->
                count(state)
                pool.read(state, blocks.map { reads.blockCall(it) }, reserve)
            } ?: return Outcome.FAILED
            repo.insertHistory(rowsOf(events, times), stage = false)
            clearRead(events)
        }
        if (unreadable.isEmpty()) return Outcome.OK
        recordUnreadable(unreadable)
        return Outcome.FAILED
    }

    private suspend fun walk(
        lowStart: Long,
        floorBlock: Long,
        deadlineMs: Long,
        stop: () -> Boolean,
        onLow: suspend (Long) -> Unit,
    ): Long {
        return pool.archive.descend(lowStart, floorBlock, clock, deadlineMs, stop, onLow) { state, from, to ->
            scan(state, Chunk(from, to))
        }
    }

    private suspend fun scan(state: EndpointState, c: Chunk): Outcome {
        val calls = filters.map { reads.logsCall(it, c.from, c.to) }
        count(state)
        val results = pool.read(state, calls, reserve)
        val errors = results.filterIsInstance<RpcResult.Err>()
        if (errors.any { tooBig(it) }) return Outcome.RANGE_TOO_BIG
        if (errors.any { it.isArchiveRefused }) return Outcome.ARCHIVE_REFUSED
        if (errors.isNotEmpty()) return Outcome.FAILED
        val (parsed, unreadable) = split(results.flatMap { (it as RpcResult.Ok).value.arr })
        val events = parsed.filter { !it.removed }
        if (events.isNotEmpty()) {
            val times = blockTimes(events) { blocks ->
                count(state)
                pool.read(state, blocks.map { reads.blockCall(it) }, reserve)
            } ?: return Outcome.FAILED
            repo.insertHistory(rowsOf(events, times))
        }
        if (!recordUnreadable(unreadable.filter { !EthLogSkip.removed(it) })) return Outcome.FAILED
        return Outcome.OK
    }

    private fun split(logs: List<JsonValue>): Pair<List<TransferEvent>, List<JsonValue>> {
        val events = ArrayList<TransferEvent>()
        val unreadable = ArrayList<JsonValue>()
        for (log in logs) {
            val ev = runCatching { EthParse.transfer(log) }.getOrNull()
            if (ev != null) events += ev else unreadable += log
        }
        return events to unreadable
    }

    private suspend fun recordUnreadable(logs: List<JsonValue>): Boolean {
        val now = clock.nowMs()
        return logs.all { log ->
            val context = EthLogSkip.block(log)?.let { "block=$it" } ?: ""
            HistorySkips.record(repo, ChainKind.ETH, reads.net.network, EthLogSkip.id(log), HistorySkips.Reason.UNREADABLE, now, context)
        }
    }

    private suspend fun clearRead(events: List<TransferEvent>) {
        val skips = HistorySkips.all(repo, ChainKind.ETH, reads.net.network)
        if (skips.isEmpty()) return
        val ids = events.mapNotNull(EthLogSkip::idOf).toSet()
        skips.filter { it.id in ids }.forEach { HistorySkips.clear(repo, ChainKind.ETH, reads.net.network, it.id) }
    }

    private suspend fun blockTimes(
        events: List<TransferEvent>,
        fetch: suspend (List<Long>) -> List<RpcResult>,
    ): Map<Long, Long>? {
        val chain = reads.net.chainId
        val times = HashMap<Long, Long>()
        events.forEach { ev -> ev.blockTime?.let { times[ev.blockNumber] = it } }
        times.putAll(repo.blockTimes(chain, events.map { it.blockNumber }.distinct().filter { it !in times }))
        val missing = events.map { it.blockNumber }.distinct().filter { it !in times }
        if (missing.isNotEmpty()) {
            fetch(missing).forEachIndexed { i, r ->
                (r as? RpcResult.Ok)?.value?.get("timestamp")?.stringOrNull?.let { times[missing[i]] = Hex.quantityLong(it) * 1000 }
            }
            if (missing.any { it !in times }) return null
        }
        repo.saveBlockTimes(chain, times)
        return times
    }

    private fun rowsOf(events: List<TransferEvent>, times: Map<Long, Long>): List<TxRow> =
        events.mapNotNull { ev ->
            val incoming = ev.to.lowercase() == me
            val outgoing = ev.from.lowercase() == me
            if (!incoming && !outgoing) return@mapNotNull null
            if (ev.amount.signum() == 0) return@mapNotNull null
            val asset = reads.net.tokens.firstOrNull { reads.net.tokenContract(it).equals(ev.token, ignoreCase = true) } ?: return@mapNotNull null
            val at = times.getValue(ev.blockNumber)
            TxRow(
                hash = ev.txHash, logIndex = ev.logIndex, direction = if (incoming) Direction.IN else Direction.OUT, asset = asset,
                counterparty = if (incoming) ev.from else ev.to, amount = ev.amount, status = TxStatus.FINAL,
                block = ev.blockNumber, blockHash = ev.blockHash, createdAt = at, updatedAt = at, blockTime = at,
            )
        }

    private fun count(state: EndpointState) {
        requestsByEndpoint.merge(state.config.id, 1, Int::plus)
    }

    private fun tooBig(e: RpcResult.Err): Boolean =
        e.isRangeLimit || e.message.contains("too many", ignoreCase = true) && !e.isRateLimit

    companion object {
        const val SOURCE = "logs"
        const val STREAM = "tokens"
    }
}

internal object EthLogSkip {
    private val TX_HASH = Regex("0x[0-9a-fA-F]{64}")

    fun id(log: JsonValue): String {
        val hash = runCatching { log["transactionHash"].stringOrNull }.getOrNull()?.takeIf { TX_HASH.matches(it) }
        val index = runCatching { log["logIndex"].stringOrNull?.let(Hex::quantityLong) }.getOrNull()?.takeIf { it >= 0 }
        if (hash != null && index != null) return key(hash, index)
        val digest = MessageDigest.getInstance("SHA-256").digest(JsonValue.toJson(log).toByteArray(Charsets.UTF_8))
        return "log_" + Hex.encode(digest.copyOf(8)).removePrefix("0x")
    }

    fun idOf(ev: TransferEvent): String? = ev.txHash.takeIf { TX_HASH.matches(it) && ev.logIndex >= 0 }?.let { key(it, ev.logIndex) }

    private fun key(hash: String, index: Long) = "${hash.lowercase()}_$index"

    fun block(log: JsonValue): Long? = runCatching { Hex.quantityLong(log["blockNumber"].string) }.getOrNull()

    fun removed(log: JsonValue): Boolean = runCatching { log["removed"] == JsonValue.Bool(true) }.getOrDefault(false)

    fun named(log: JsonValue): Set<String> =
        runCatching { log["topics"].arr }.getOrDefault(emptyList()).drop(1).take(2)
            .mapNotNull { t -> runCatching { Abi.address(Hex.decode(t.string)).lowercase() }.getOrNull() }.toSet()
}
