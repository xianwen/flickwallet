package app.flickwallet.data.sync

import app.flickwallet.core.ChainKind
import app.flickwallet.sync.history.BatchHistory
import app.flickwallet.sync.history.BatchHistory.Window
import app.flickwallet.data.protocol.EthProfile
import app.flickwallet.data.rpc.isRangeLimit
import app.flickwallet.data.eth.Abi
import app.flickwallet.data.eth.EthParse
import app.flickwallet.data.eth.EthReads
import app.flickwallet.data.eth.TransferEvent
import app.flickwallet.data.history.EthLogSkip
import app.flickwallet.data.history.HistorySkips
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.json.jArr
import app.flickwallet.data.json.jObj
import app.flickwallet.data.json.jStr
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.rpc.RpcCall
import app.flickwallet.data.rpc.RpcException
import app.flickwallet.data.rpc.RpcResult
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.data.store.WalletRepository

class LogTarget(val range: Long, val send: suspend (List<RpcCall>) -> List<RpcResult>)

fun interface LogLane {
    suspend fun target(): LogTarget
}

class LogScanner(
    private val reads: EthReads,
    private val repoFor: (Long) -> WalletRepository,
    private val clock: Clock,
    private val onHole: suspend (Long) -> Unit = {},
    private val maxResponseBytes: Long = MAX_RESPONSE_BYTES,
    private val onUntimed: () -> Unit = {},
) {
    suspend fun cursor(walletId: Long): Long? = repoFor(walletId).historyPosition()

    suspend fun subscribed(id: Long, head: Long) {
        BatchHistory.Move.subscribed(id, cursor(id), head)?.let { repoFor(id).advanceHistory(it) }
    }

    private val baselineChecked: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private val baselineOwed: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun keepBaselineChecked(ids: Set<Long>) {
        baselineChecked.retainAll(ids)
        baselineOwed.retainAll(ids)
    }

    suspend fun owedBaselines(wallets: List<SyncWallet>): Set<Long> {
        for (w in wallets) {
            if (!baselineChecked.add(w.id)) continue
            if (repoFor(w.id).meta(META_LOGS_CURSOR) == null) baselineOwed += w.id
        }
        return wallets.map { it.id }.filter { it in baselineOwed }.toSet()
    }

    suspend fun fillBaselines(ids: Set<Long>, head: Long) {
        for (id in ids) {
            if (id !in baselineOwed) continue
            repoFor(id).noteBaselineHead(head, clock.nowMs())
            baselineOwed -= id
        }
    }

    suspend fun noteBaselineHeads(wallets: List<SyncWallet>, head: Long) = fillBaselines(owedBaselines(wallets), head)

    suspend fun starts(wallets: List<SyncWallet>, head: Long): Map<Long, Long> {
        val out = HashMap<Long, Long>()
        for (w in wallets) {
            val movement = BatchHistory.Move.start(w.id, cursor(w.id), head, MAX_BEHIND)
            out[w.id] = repoFor(w.id).advanceHistory(movement) ?: continue
            if (movement.skipped != null) runCatching { onHole(w.id) }
        }
        return out
    }

    fun plan(wallets: List<SyncWallet>, cursors: Map<Long, Long>, end: Long, range: Long): Window? =
        Window.plan(wallets, cursors, end, range)

    fun calls(w: Window): List<RpcCall> = calls(w.wallets, w.from, w.to)

    private fun calls(wallets: List<SyncWallet>, from: Long, to: Long): List<RpcCall> =
        wallets.chunked(MAX_TOPICS).flatMap { chunk -> filters(chunk).map { reads.logsCall(it, from, to) } }

    fun filters(wallets: List<SyncWallet>): List<JsonValue> {
        val tokens = JsonValue.Arr(reads.net.tokens.map { jStr(reads.net.tokenContract(it)!!) })
        val list = JsonValue.Arr(wallets.map { jStr(Abi.addressTopic(it.address)) })
        return listOf(
            jObj("address" to tokens, "topics" to jArr(jStr(Abi.TRANSFER_TOPIC), list)),
            jObj("address" to tokens, "topics" to jArr(jStr(Abi.TRANSFER_TOPIC), JsonValue.Null, list)),
        )
    }

    suspend fun apply(
        w: Window,
        results: List<RpcResult>,
        touched: MutableSet<Long> = HashSet(),
        capTo: Long = w.to,
    ): Set<Long>? {
        if (results.size != calls(w).size || results.any { it !is RpcResult.Ok }) return null
        val logs = try {
            results.flatMap { r -> (r as RpcResult.Ok).value.arr }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val events = ArrayList<TransferEvent>()
        val unreadable = ArrayList<JsonValue>()
        for (log in logs) {
            val ev = runCatching { EthParse.transfer(log) }.getOrNull()
            if (ev != null) events += ev else unreadable += log
        }
        val end = w.end(capTo)
        val holes = HashSet<Long>()
        try {
            events.filter { it.blockNumber <= end }.forEach { ev -> onTransfer(w.wallets, ev, strict = true)?.let { touched += it } }
            unreadable.forEach { holes += keepUnreadable(w, it, end) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val moved = HashSet<Long>()
        for (wallet in w.wallets) {
            val movement = w.advance(wallet.id, cursor(wallet.id), capTo) ?: continue
            repoFor(wallet.id).advanceHistory(movement) ?: continue
            if (movement.skipped != null) runCatching { onHole(wallet.id) }
            moved += wallet.id
        }
        holes.forEach { runCatching { onHole(it) } }
        return moved
    }

    private suspend fun keepUnreadable(w: Window, log: JsonValue, end: Long): Set<Long> {
        if (EthLogSkip.removed(log)) return emptySet()
        val block = EthLogSkip.block(log)
        if (block != null && block > end) return emptySet()
        val blocks = if (block != null && block >= w.from) block..block else w.from..end
        val named = EthLogSkip.named(log)
        val live = w.wallets.filter { !repoFor(it.id).removed }
        val owners = live.filter { it.address.lowercase() in named }.ifEmpty { live }
        val id = EthLogSkip.id(log)
        val now = clock.nowMs()
        for (owner in owners) {
            val repo = repoFor(owner.id)
            val recorded = HistorySkips.record(
                repo, ChainKind.ETH, reads.net.network, id, HistorySkips.Reason.UNREADABLE, now, "blocks=${blocks.first}-${blocks.last}",
            )
            check(recorded) { "history skip records are full" }
            w.unread(owner.id, blocks)
        }
        return owners.map { it.id }.toSet()
    }

    suspend fun onTransfer(wallets: List<SyncWallet>, ev: TransferEvent, strict: Boolean = false): Long? {
        val named = wallets.filter { (it.address.equals(ev.to, true) || it.address.equals(ev.from, true)) && !repoFor(it.id).removed }
        if (named.isEmpty()) return null
        if (ev.removed) {
            named.forEach { runCatching { repoFor(it.id).removeTransfer(ev.txHash, ev.logIndex) } }
            return ev.blockNumber
        }
        if (ev.amount.signum() == 0) return null
        val asset = reads.net.tokens.firstOrNull { reads.net.tokenContract(it).equals(ev.token, ignoreCase = true) } ?: return null
        val now = clock.nowMs()
        var storedAny = false
        for (w in named) {
            val incoming = w.address.equals(ev.to, true)
            val row = TxRow(
                hash = ev.txHash, logIndex = ev.logIndex, direction = if (incoming) Direction.IN else Direction.OUT,
                asset = asset, counterparty = if (incoming) ev.from else ev.to, amount = ev.amount,
                status = TxStatus.CONFIRMED, block = ev.blockNumber, blockHash = ev.blockHash,
                createdAt = now, updatedAt = now,
                blockTime = ev.blockTime,
            )
            val stored = try {
                repoFor(w.id).upsertTransfer(row)
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (strict) throw e
                false
            }
            if (stored) storedAny = true
        }
        if (storedAny && ev.blockTime == null) runCatching { onUntimed() }
        ev.blockTime?.let { t -> runCatching { repoFor(named.first().id).saveBlockTimes(reads.net.chainId, mapOf(ev.blockNumber to t)) } }
        return ev.blockNumber
    }

    suspend fun scan(wallets: List<SyncWallet>, head: Long, lane: LogLane, maxWindows: Int = Int.MAX_VALUE): BatchHistory.Scan.Completion {
        val pass = BatchHistory.Scan(wallets, starts(wallets, head), head, maxWindows, maxResponseBytes)
        val touched = HashSet<Long>()
        while (true) {
            val target = lane.target()
            val window = pass.next(target.range) ?: break
            when (val outcome = runWindow(target, window, touched)) {
                is WindowOutcome.Done -> pass.moved(window, outcome.moved, outcome.failed, outcome.bytes)
                is WindowOutcome.TooBig -> pass.failed(window, outcome.error, tooBig = true)
                is WindowOutcome.Failed -> pass.failed(window, outcome.error, tooBig = false)
            }
        }
        return pass.finish(touched)
    }

    private sealed interface WindowOutcome {
        class Done(val moved: Set<Long>, val failed: Set<Long>, val bytes: Long = 0) : WindowOutcome
        class TooBig(val error: Throwable) : WindowOutcome
        class Failed(val error: Throwable) : WindowOutcome
    }

    private suspend fun runWindow(target: LogTarget, w: Window, touched: MutableSet<Long>): WindowOutcome {
        var last: Throwable? = null
        var transportFailed = false
        repeat(2) {
            val results = try {
                target.send(calls(w))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                last = e
                transportFailed = true
                return@repeat
            }
            val errors = results.filterIsInstance<RpcResult.Err>()
            errors.firstOrNull { it.isRangeLimit }?.let { return WindowOutcome.TooBig(RpcException.Rpc(it.code, it.message)) }
            val err = errors.firstOrNull()
            apply(w, results, touched)?.let { moved ->
                val bytes = results.sumOf { r -> (r as? RpcResult.Ok)?.value?.let { JsonValue.toJson(it).length.toLong() } ?: 0L }
                return WindowOutcome.Done(moved, w.wallets.map { it.id }.toSet() - moved, bytes)
            }
            last = RpcException.Rpc(err?.code ?: 0, err?.message ?: "logs failed")
        }
        if (transportFailed) return WindowOutcome.Failed(last ?: RpcException.AllFailed(null))
        if (w.wallets.size == 1) return WindowOutcome.Failed(last ?: RpcException.AllFailed(null))
        val moved = HashSet<Long>()
        val failed = HashSet<Long>()
        for (wallet in w.wallets) {
            val one = w.only(wallet)
            val ok = runCatching { apply(one, target.send(calls(one)), touched) }.getOrNull()
            if (ok != null) moved += ok else failed += wallet.id
        }
        if (moved.isEmpty()) return WindowOutcome.Failed(last ?: RpcException.AllFailed(null))
        return WindowOutcome.Done(moved, failed)
    }

    companion object {
        const val META_LOGS_CURSOR = "logs_scanned_to"

        const val MAX_BEHIND = EthProfile.MAX_BEHIND

        const val MAX_TOPICS = EthProfile.MAX_TOPICS

        const val MAX_RESPONSE_BYTES = EthProfile.MAX_RESPONSE_BYTES
    }
}
