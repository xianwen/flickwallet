package app.flickwallet.data.history

import app.flickwallet.sync.history.BatchHistory
import java.math.BigInteger
import java.time.Instant
import kotlinx.coroutines.CancellationException
import app.flickwallet.core.AddressCheck
import app.flickwallet.core.FlickCore
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.json.jObj
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.HistoryProgress
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.data.store.WalletRepository

import app.flickwallet.data.sync.DispatchWindow
class HistorySync(
    private val client: BlockscoutClient,
    private val repo: WalletRepository,
    private val net: EthNetwork,
    account: String,
    private val clock: Clock = Clock.System,
) {
    private val me = account.lowercase()
    private val base = "/api/v2/addresses/$account"

    private data class Stream(val key: String, val path: String, val params: Map<String, String>, val asset: AssetId?)

    private val streams: List<Stream> = HistoryStreams.of(net).map { (key, asset) ->
        when (key) {
            HistoryStreams.TXS -> Stream(key, "$base/transactions", emptyMap(), null)
            HistoryStreams.INTERNAL -> Stream(key, "$base/internal-transactions", emptyMap(), null)
            else -> Stream(key, "$base/token-transfers", mapOf("type" to "ERC-20", "token" to net.tokenContract(asset)!!), asset)
        }
    }

    val streamKeys: List<String> get() = streams.map { it.key }

    val gate: HostGate get() = client.gate

    var requests = 0
        private set

    suspend fun isDone(): Boolean = streams.all { prog(it).done }

    private suspend fun firstOk(s: Stream): Boolean = repo.meta(HistoryStreams.okKey(s.key)) != null || prog(s).done

    suspend fun firstFailed(): Boolean = streams.any { !firstOk(it) && repo.meta(HistoryStreams.errKey(it.key)) != null }

    suspend fun pendingStreams(extra: Boolean? = null): List<String> = streams.filter { s ->
        if (firstOk(s)) return@filter false
        val pages = repo.meta(HistoryStreams.pagesKey(s.key))?.toIntOrNull() ?: 0
        extra == null || extra == (pages > 0)
    }.map { it.key }

    suspend fun fetchNewest(stream: String): FirstResult {
        val s = streams.firstOrNull { it.key == stream } ?: return FirstResult.Done
        if (firstOk(s)) return FirstResult.Done
        val err = HistoryStreams.errKey(s.key)
        val params = prog(s).nextPage?.let { paramsOf(JsonValue.parse(it)) } ?: emptyMap()
        val p = try {
            requests++
            client.get(s.path, s.params + params)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            repo.putMeta(err, clock.nowMs().toString())
            val history = e as? HistoryException
            return FirstResult.Failed(history?.retryAfterMs, history?.failure ?: HistoryFailure.Unexpected)
        }
        val (valid, ended) = try {
            val (items, valid) = insertCounted(s, p)
            valid to savePage(s, items, p["next_page_params"])
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            repo.putMeta(err, clock.nowMs().toString())
            return FirstResult.Failed(null, HistoryFailure.Unexpected)
        }
        if (repo.meta(err) != null) repo.deleteMeta(err)
        val pages = (repo.meta(HistoryStreams.pagesKey(s.key))?.toIntOrNull() ?: 0) + 1
        return if (BatchHistory.first(valid, ended, pages, HistoryStreams.EXTRA_PAGES)) {
            repo.putMeta(HistoryStreams.okKey(s.key), "1")
            FirstResult.Done
        } else {
            repo.putMeta(HistoryStreams.pagesKey(s.key), pages.toString())
            FirstResult.More
        }
    }

    suspend fun requestCatchUp() {
        for (s in streams) {
            val key = HistoryStreams.catchKey(s.key)
            val state = repo.meta(key)
            val failed = state != null && state != HistoryStreams.CATCH_START && repo.meta(HistoryStreams.catchErrKey(s.key)) != null
            if (state == null || failed) repo.putMeta(key, HistoryStreams.CATCH_START)
        }
    }

    suspend fun restartCatchUp() {
        for (s in streams) repo.putMeta(HistoryStreams.catchKey(s.key), HistoryStreams.CATCH_START)
    }

    suspend fun catchUpStreams(): List<String> =
        streams.filter { repo.meta(HistoryStreams.catchKey(it.key)) != null }.map { it.key }

    data class CatchError(val why: HistoryFailure, val atMs: Long)

    suspend fun catchUpErrors(): Map<String, CatchError> = streams.mapNotNull { s ->
        if (repo.meta(HistoryStreams.catchKey(s.key)) == null) return@mapNotNull null
        repo.meta(HistoryStreams.catchErrKey(s.key))?.let { s.key to decodeError(it) }
    }.toMap()

    suspend fun failCatchUp(keys: Collection<String>, why: HistoryFailure) {
        for (k in keys) if (repo.meta(HistoryStreams.catchKey(k)) != null) noteCatchError(k, why)
    }

    private suspend fun noteCatchError(stream: String, why: HistoryFailure) =
        repo.putMeta(HistoryStreams.catchErrKey(stream), "${clock.nowMs()} ${why.code()}")

    private suspend fun clearCatchError(stream: String) {
        val k = HistoryStreams.catchErrKey(stream)
        if (repo.meta(k) != null) repo.deleteMeta(k)
    }

    private fun decodeError(v: String): CatchError {
        val at = v.substringBefore(' ').toLongOrNull() ?: 0L
        return CatchError(HistoryFailure.decode(v.substringAfter(' ', "")), at)
    }

    @Volatile
    var lastCapped: Boolean = false
        private set

    fun clearCapped() {
        lastCapped = false
    }

    suspend fun catchUp(stream: String, deep: Long? = null): FirstResult {
        val s = streams.firstOrNull { it.key == stream } ?: return FirstResult.Done
        val key = HistoryStreams.catchKey(s.key)
        val state = repo.meta(key) ?: return FirstResult.Done
        val page = passPage(state)
        val p = try {
            requests++
            client.get(s.path, s.params + passParams(state))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val history = e as? HistoryException
            val failure = history?.failure ?: HistoryFailure.Unexpected
            if (history?.retryAfterMs == null) noteCatchError(s.key, failure)
            return FirstResult.Failed(history?.retryAfterMs, failure, sent = history?.local != true)
        }
        val read = try {
            insertFresh(s, p)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            noteCatchError(s.key, HistoryFailure.Unexpected)
            return FirstResult.Failed(null, HistoryFailure.Unexpected)
        }
        clearCatchError(s.key)
        val blocks = read.items.mapNotNull { long(it["block_number"]) }
        blocks.maxOrNull()?.let { highest ->
            val cur = prog(s)
            if ((cur.newestBlock ?: Long.MIN_VALUE) < highest) save(cur.copy(newestBlock = highest))
        }
        val next = p["next_page_params"]
        return when (BatchHistory.page(deep, blocks.minOrNull(), read.valid, read.fresh, next.isNull, page, CATCH_PAGES)) {
            BatchHistory.Stop.END -> {
                repo.finishStream(net, s.key, state, clock.nowMs())
                FirstResult.Done
            }
            BatchHistory.Stop.CAP -> {
                repo.deleteMeta(key)
                lastCapped = true
                FirstResult.Done
            }
            BatchHistory.Stop.CONTINUE -> {
                repo.putMeta(key, passEncode(page + 1, next))
                FirstResult.More
            }
        }
    }

    suspend fun resolveBalanceRows() {
        if (repo.meta(META_RESOLVED) != null) return
        val head = try {
            indexedHead()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return
        repo.deleteBalanceRowsUpTo(head)
        repo.putMeta(META_RESOLVED, head.toString())
    }

    private fun passPage(state: String): Int =
        if (state == HistoryStreams.CATCH_START) 0 else runCatching { long(JsonValue.parse(state)["page"])?.toInt() ?: 0 }.getOrDefault(0)

    private fun passParams(state: String): Map<String, String> =
        if (state == HistoryStreams.CATCH_START) emptyMap() else runCatching { paramsOf(JsonValue.parse(state)["next"]) }.getOrDefault(emptyMap())

    private fun passEncode(page: Int, next: JsonValue): String =
        JsonValue.toJson(jObj("page" to JsonValue.Num(page.toString()), "next" to next))

    suspend fun progress(): Progress {
        val ps = streams.map { prog(it) }
        val open = ps.filter { !it.done }
        val reached = if (open.isEmpty()) null else open.map { it.oldestTime ?: Long.MAX_VALUE }.maxOrNull()?.takeIf { it != Long.MAX_VALUE }
        return Progress(open.isEmpty(), reached, ps.sumOf { it.fetched }, repo.meta(META_TOTAL)?.toLongOrNull(), repo.meta(META_ERR), repo.meta(META_RETRY_AT)?.toLongOrNull())
    }

    data class Progress(val done: Boolean, val checkedBackToMs: Long?, val fetched: Long, val total: Long?, val lastError: String?, val retryAtMs: Long?)

    private suspend fun prog(s: Stream): HistoryProgress = repo.progress(SOURCE, s.key) ?: HistoryProgress(SOURCE, s.key)

    private suspend fun save(p: HistoryProgress) = repo.saveProgress(p, clock.nowMs())

    suspend fun olderStreams(): List<String> = streams.filter { firstOk(it) && !prog(it).done }.map { it.key }

    private suspend fun olderEnded() {
        if (streams.filter { it.asset == null }.all { prog(it).done }) resolveBalanceRows()
        if (isDone()) repo.putMeta(META_OK, clock.nowMs().toString())
    }

    suspend fun older(stream: String): FirstResult {
        val s = streams.firstOrNull { it.key == stream } ?: return FirstResult.Done
        if (prog(s).done) return FirstResult.Done.also { olderEnded() }
        return try {
            if (repo.meta(META_TOTAL) == null) try {
                DispatchWindow.check()
                counters()
            } catch (e: CancellationException) { throw e } catch (_: Exception) { }
            val params = prog(s).nextPage?.let { paramsOf(JsonValue.parse(it)) } ?: emptyMap()
            DispatchWindow.check()
            requests++
            val p = client.get(s.path, s.params + params)
            if (savePage(s, insert(s, p), p["next_page_params"])) FirstResult.Done.also { olderEnded() } else FirstResult.More
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            noteError(e)
            val history = e as? HistoryException
            FirstResult.Failed(history?.retryAfterMs, history?.failure ?: HistoryFailure.Unexpected)
        }
    }

    private suspend fun savePage(s: Stream, items: List<JsonValue>, next: JsonValue): Boolean {
        var cur = prog(s)
        if (cur.newestBlock == null) cur = cur.copy(newestBlock = items.mapNotNull { long(it["block_number"]) }.maxOrNull() ?: 0)
        items.mapNotNull { ts(it) }.minOrNull()?.let { cur = cur.copy(oldestTime = minOf(it, cur.oldestTime ?: it)) }
        if (next.isNull) {
            save(cur.copy(done = true, nextPage = null))
            return true
        }
        save(cur.copy(nextPage = JsonValue.toJson(next)))
        return false
    }

    private suspend fun insert(s: Stream, page: JsonValue): List<JsonValue> = insertFresh(s, page).items

    private class Read(val items: List<JsonValue>, val valid: Int, val fresh: Int)

    private suspend fun insertCounted(s: Stream, page: JsonValue): Pair<List<JsonValue>, Int> =
        insertFresh(s, page).let { it.items to it.valid }

    private suspend fun insertFresh(s: Stream, page: JsonValue): Read {
        val items = page["items"].arr
        val rows = items.mapNotNull { item -> runCatching { rowOf(s, item) }.getOrNull() }
        val added = repo.insertHistory(rows)
        val cur = prog(s)
        save(cur.copy(fetched = cur.fetched + items.size))
        return Read(items, rows.size, added)
    }

    private suspend fun counters() {
        val c = client.get("$base/counters")
        val total = listOf("transactions_count", "token_transfers_count").sumOf { long(c[it]) ?: 0 }
        repo.putMeta(META_TOTAL, total.toString())
    }

    private suspend fun indexedHead(): Long? =
        client.get("/api/v2/blocks", mapOf("type" to "block"))["items"].arr.firstOrNull()?.let { long(it["height"]) }

    private fun rowOf(s: Stream, item: JsonValue): TxRow? = when {
        s.asset != null -> tokenRow(s.asset, item)
        s.key == "txs" -> txRow(item)
        else -> internalRow(item)
    }

    private fun txRow(it: JsonValue): TxRow? {
        if (it["status"].stringOrNull != "ok") return null
        val value = BigInteger(it["value"].stringOrNull ?: return null)
        if (value.signum() <= 0) return null
        val from = address(it["from"]) ?: return null
        val to = address(it["to"]) ?: return null
        val out = from.equals(me, ignoreCase = true)
        if (!out && !to.equals(me, ignoreCase = true)) return null
        return row(it["hash"].string, -2, out, AssetId.ETH, if (out) to else from,
            value, it, fee = if (out) it["fee"]["value"].stringOrNull?.let(::BigInteger) else null)
    }

    private fun internalRow(it: JsonValue): TxRow? {
        if (it["success"] != JsonValue.Bool(true)) return null
        val value = BigInteger(it["value"].stringOrNull ?: return null)
        if (value.signum() <= 0) return null
        val from = address(it["from"]) ?: return null
        val to = address(it["to"]) ?: return null
        val out = from.equals(me, ignoreCase = true)
        if (!out && !to.equals(me, ignoreCase = true)) return null
        val index = index(it["index"]) ?: return null
        return row(it["transaction_hash"].string, -10 - index, out, AssetId.ETH, if (out) to else from, value, it)
    }

    private fun tokenRow(asset: AssetId, it: JsonValue): TxRow? {
        if (address(it["token"]["address_hash"]) != net.tokenContract(asset)) return null
        val from = address(it["from"]) ?: return null
        val to = address(it["to"]) ?: return null
        val incoming = to.equals(me, ignoreCase = true)
        val out = from.equals(me, ignoreCase = true)
        if (!incoming && !out) return null
        val value = BigInteger(it["total"]["value"].string)
        if (value.signum() <= 0) return null
        return row(it["transaction_hash"].string, index(it["log_index"]) ?: return null, !incoming, asset,
            if (incoming) from else to, value, it)
    }

    private fun address(v: JsonValue): String? {
        val raw = (if (v is JsonValue.Obj) v["hash"] else v).stringOrNull ?: return null
        if (raw.equals(ZERO_ADDRESS, ignoreCase = true)) return ZERO_ADDRESS
        return when (val c = FlickCore.validateAddress(net.network, raw)) {
            is AddressCheck.Valid -> c.normalized
            else -> throw IllegalArgumentException("not an address")
        }
    }

    private fun index(v: JsonValue): Long? = long(v)?.takeIf { it in 0..Int.MAX_VALUE.toLong() }

    private fun row(
        hash: String, logIndex: Long, out: Boolean, asset: AssetId, counterparty: String?, amount: BigInteger,
        it: JsonValue, fee: BigInteger? = null,
    ): TxRow {
        require(TX_HASH.matches(hash)) { "not a tx hash" }
        val time = ts(it)
        val at = time ?: clock.nowMs()
        return TxRow(
            hash = hash, logIndex = logIndex, direction = if (out) Direction.OUT else Direction.IN, asset = asset,
            counterparty = counterparty, amount = amount, status = TxStatus.FINAL, block = long(it["block_number"]), fee = fee,
            createdAt = at, updatedAt = at, blockTime = time,
        )
    }

    private fun ts(it: JsonValue): Long? {
        val t = it["timestamp"].stringOrNull?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: return null
        val now = clock.nowMs()
        return if (t > now + FUTURE_MARGIN_MS) now else t
    }

    private suspend fun noteError(e: Throwable?) {
        repo.putMeta(META_ERR_AT, clock.nowMs().toString())
        repo.putMeta(META_ERR, e?.message ?: "error")
    }

    private fun paramsOf(next: JsonValue): Map<String, String> = next.obj.mapNotNull { (k, v) ->
        when (v) {
            is JsonValue.Str -> k to v.value
            is JsonValue.Num -> k to v.raw
            is JsonValue.Bool -> k to v.value.toString()
            else -> null
        }
    }.toMap()

    private fun long(v: JsonValue): Long? = when (v) {
        is JsonValue.Num -> v.raw.toLongOrNull()
        is JsonValue.Str -> v.value.toLongOrNull()
        else -> null
    }

    companion object {
        const val SOURCE = "blockscout"
        const val META_OK = "hist_ok_ms"
        const val META_ERR_AT = "hist_err_ms"
        const val META_ERR = "hist_err"
        const val META_RETRY_AT = "hist_retry_at"
        const val META_TOTAL = "hist_total"
        const val META_RESOLVED = "hist_resolved_to"

        const val CATCH_PAGES = 500

        private const val ZERO_ADDRESS = "0x0000000000000000000000000000000000000000"

        private val TX_HASH = Regex("0x[0-9a-fA-F]{64}")

        private const val FUTURE_MARGIN_MS = 3_600_000L
    }
}
