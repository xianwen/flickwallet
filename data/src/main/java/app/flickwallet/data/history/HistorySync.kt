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
import app.flickwallet.data.net.NetFailure
class HistorySync(
    private val hosts: HistoryHosts,
    private val repo: WalletRepository,
    private val net: EthNetwork,
    private val account: String,
    private val clock: Clock = Clock.System,
) {
    constructor(client: HistoryClient, repo: WalletRepository, net: EthNetwork, account: String, clock: Clock = Clock.System, api: HistoryApi = BlockscoutApi) :
        this(HistoryHosts.single(client, api), repo, net, account, clock)

    private val me = account.lowercase()

    private data class Stream(val key: String, val asset: AssetId?)

    private val streams: List<Stream> = HistoryStreams.of(net).map { (key, a) ->
        Stream(key, a.takeIf { key != HistoryStreams.TXS && key != HistoryStreams.INTERNAL })
    }

    private fun request(h: HistoryHost, s: Stream, more: Map<String, String>): Pair<String, Map<String, String>> =
        h.api.path(s.key, account) to h.api.pageParams + h.api.streamParams(s.key, s.asset?.let { net.tokenContract(it)!! }) + more

    val streamKeys: List<String> get() = streams.map { it.key }

    val gate: HostGate get() = hosts.current().gate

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
        val h = hosts.current()
        val params = prog(s, h).nextPage?.let { h.api.cursorParams(it) } ?: emptyMap()
        val p = try {
            requests++
            request(h, s, params).let { (path, q) -> h.client.get(path, q) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            repo.putMeta(err, clock.nowMs().toString())
            if (params.isNotEmpty() && badCursor(e)) save(prog(s, h).copy(nextPage = null))
            val history = e as? HistoryException
            return FirstResult.Failed(history?.retryAfterMs, history?.failure ?: HistoryFailure.Unexpected)
        }
        val (valid, ended) = try {
            val page = h.api.page(s.key, p)
            val (items, valid) = insertCounted(s, page, h)
            valid to savePage(s, items, page.next, h)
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
        val stored = repo.meta(key) ?: return FirstResult.Done
        val h = hosts.current()
        val state = if (hostOf(stored) == h.id) stored else HistoryStreams.CATCH_START
        val page = passPage(state)
        val floor = if (state == HistoryStreams.CATCH_START) prog(s, h).newestBlock else passLong(state, "floor")
        val top = passLong(state, "top")
        val p = try {
            requests++
            request(h, s, passParams(state, h)).let { (path, q) -> h.client.get(path, q) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val history = e as? HistoryException
            val failure = history?.failure ?: HistoryFailure.Unexpected
            if (state != HistoryStreams.CATCH_START && badCursor(e)) repo.putMeta(key, HistoryStreams.CATCH_START)
            if (history?.retryAfterMs == null) noteCatchError(s.key, failure)
            return FirstResult.Failed(history?.retryAfterMs, failure, sent = history?.local != true)
        }
        val page2 = try {
            h.api.page(s.key, p)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            noteCatchError(s.key, HistoryFailure.Unexpected)
            return FirstResult.Failed(null, HistoryFailure.Unexpected)
        }
        val read = try {
            insertFresh(s, page2, h)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            noteCatchError(s.key, HistoryFailure.Unexpected)
            return FirstResult.Failed(null, HistoryFailure.Unexpected)
        }
        clearCatchError(s.key)
        val blocks = read.items.mapNotNull { it.block }
        val newTop = listOfNotNull(top, blocks.maxOrNull()).maxOrNull()
        val next = page2.next
        return when (BatchHistory.page(deep, blocks.minOrNull(), read.valid, read.fresh, next == null, page, CATCH_PAGES, floor)) {
            BatchHistory.Stop.END -> {
                val cur = prog(s, h)
                if (newTop != null && (cur.newestBlock ?: Long.MIN_VALUE) < newTop) save(cur.copy(newestBlock = newTop))
                repo.finishStream(net, s.key, stored, clock.nowMs())
                FirstResult.Done
            }
            BatchHistory.Stop.CAP -> {
                repo.deleteMeta(key)
                lastCapped = true
                FirstResult.Done
            }
            BatchHistory.Stop.CONTINUE -> {
                repo.putMeta(key, passEncode(page + 1, checkNotNull(next), h, floor, newTop))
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

    private fun passParams(state: String, h: HistoryHost): Map<String, String> =
        if (state == HistoryStreams.CATCH_START) emptyMap() else runCatching {
            val n = JsonValue.parse(state)["next"]
            h.api.cursorParams(if (n is JsonValue.Str) n.value else JsonValue.toJson(n))
        }.getOrDefault(emptyMap())

    private fun hostOf(state: String): String? =
        if (state == HistoryStreams.CATCH_START) null else runCatching { JsonValue.parse(state)["host"].stringOrNull }.getOrNull()

    private fun passEncode(page: Int, next: String, h: HistoryHost, floor: Long?, top: Long?): String = JsonValue.toJson(JsonValue.Obj(buildMap {
        put("page", JsonValue.Num(page.toString()))
        put("next", JsonValue.Str(next))
        put("host", JsonValue.Str(h.id))
        floor?.let { put("floor", JsonValue.Num(it.toString())) }
        top?.let { put("top", JsonValue.Num(it.toString())) }
    }))

    private fun passLong(state: String, key: String): Long? =
        if (state == HistoryStreams.CATCH_START) null else runCatching { long(JsonValue.parse(state)[key]) }.getOrNull()

    suspend fun progress(): Progress {
        val ps = streams.map { prog(it) }
        val open = ps.filter { !it.done }
        val reached = if (open.isEmpty()) null else open.map { it.oldestTime ?: Long.MAX_VALUE }.maxOrNull()?.takeIf { it != Long.MAX_VALUE }
        return Progress(open.isEmpty(), reached, ps.sumOf { it.fetched }, repo.meta(META_TOTAL)?.toLongOrNull(), repo.meta(META_ERR), repo.meta(META_RETRY_AT)?.toLongOrNull())
    }

    data class Progress(val done: Boolean, val checkedBackToMs: Long?, val fetched: Long, val total: Long?, val lastError: String?, val retryAtMs: Long?)

    private suspend fun prog(s: Stream, h: HistoryHost = hosts.current()): HistoryProgress = repo.progress(h.id, s.key) ?: HistoryProgress(h.id, s.key)

    private suspend fun save(p: HistoryProgress) = repo.saveProgress(p, clock.nowMs())

    suspend fun olderStreams(): List<String> = streams.filter { firstOk(it) && !prog(it).done }.map { it.key }

    private suspend fun olderEnded() {
        if (streams.filter { it.asset == null }.all { prog(it).done }) resolveBalanceRows()
        if (isDone()) repo.putMeta(META_OK, clock.nowMs().toString())
    }

    suspend fun older(stream: String): FirstResult {
        val s = streams.firstOrNull { it.key == stream } ?: return FirstResult.Done
        val h = hosts.current()
        if (prog(s, h).done) return FirstResult.Done.also { olderEnded() }
        return try {
            if (repo.meta(META_TOTAL) == null && h.api.countersPath(account) != null) try {
                DispatchWindow.check()
                counters(h)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { }
            val params = prog(s, h).nextPage?.let { h.api.cursorParams(it) } ?: emptyMap()
            DispatchWindow.check()
            requests++
            val page = h.api.page(s.key, request(h, s, params).let { (path, q) -> h.client.get(path, q) })
            if (savePage(s, insert(s, page, h), page.next, h)) FirstResult.Done.also { olderEnded() } else FirstResult.More
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            noteError(e)
            if (badCursor(e)) prog(s, h).takeIf { it.nextPage != null }?.let { save(it.copy(nextPage = null)) }
            val history = e as? HistoryException
            FirstResult.Failed(history?.retryAfterMs, history?.failure ?: HistoryFailure.Unexpected)
        }
    }

    private fun badCursor(e: Exception): Boolean = ((e as? HistoryException)?.cause as? NetFailure.Refused)?.status == 400

    private suspend fun savePage(s: Stream, items: List<Item>, next: String?, h: HistoryHost): Boolean {
        var cur = prog(s, h)
        if (cur.newestBlock == null) cur = cur.copy(newestBlock = items.mapNotNull { it.block }.maxOrNull() ?: 0)
        items.mapNotNull { ts(it) }.minOrNull()?.let { cur = cur.copy(oldestTime = minOf(it, cur.oldestTime ?: it)) }
        if (next == null) {
            save(cur.copy(done = true, nextPage = null))
            return true
        }
        save(cur.copy(nextPage = next))
        return false
    }

    private suspend fun insert(s: Stream, page: Page, h: HistoryHost): List<Item> = insertFresh(s, page, h).items

    private class Read(val items: List<Item>, val valid: Int, val fresh: Int)

    private suspend fun insertCounted(s: Stream, page: Page, h: HistoryHost): Pair<List<Item>, Int> =
        insertFresh(s, page, h).let { it.items to it.valid }

    private suspend fun insertFresh(s: Stream, page: Page, h: HistoryHost): Read {
        val items = page.items
        val rows = items.mapNotNull { item -> runCatching { rowOf(s, item) }.getOrNull() }
        val added = repo.insertHistory(rows)
        val cur = prog(s, h)
        save(cur.copy(fetched = cur.fetched + items.size))
        return Read(items, rows.size, added)
    }

    private suspend fun counters(h: HistoryHost) {
        val path = h.api.countersPath(account) ?: return
        repo.putMeta(META_TOTAL, (h.api.total(h.client.get(path)) ?: return).toString())
    }

    private suspend fun indexedHead(): Long? = hosts.current().let { h -> h.api.headPath.let { (path, params) -> h.api.head(h.client.get(path, params)) } }

    private fun rowOf(s: Stream, item: Item): TxRow? = when {
        s.asset != null -> tokenRow(s.asset, item)
        s.key == "txs" -> txRow(item)
        else -> internalRow(item)
    }

    private fun txRow(it: Item): TxRow? {
        if (!it.ok) return null
        val value = BigInteger(it.value ?: return null)
        if (value.signum() <= 0) return null
        val from = address(it.from) ?: return null
        val to = address(it.to) ?: return null
        val out = from.equals(me, ignoreCase = true)
        if (!out && !to.equals(me, ignoreCase = true)) return null
        return row(checkNotNull(it.hash), -2, out, AssetId.ETH, if (out) to else from,
            value, it, fee = if (out) it.fee?.let(::BigInteger) else null)
    }

    private fun internalRow(it: Item): TxRow? {
        if (!it.ok) return null
        val value = BigInteger(it.value ?: return null)
        if (value.signum() <= 0) return null
        val from = address(it.from) ?: return null
        val to = address(it.to) ?: return null
        val out = from.equals(me, ignoreCase = true)
        if (!out && !to.equals(me, ignoreCase = true)) return null
        val index = index(it.index) ?: return null
        return row(checkNotNull(it.hash), -10 - index, out, AssetId.ETH, if (out) to else from, value, it)
    }

    private fun tokenRow(asset: AssetId, it: Item): TxRow? {
        if (address(it.token) != net.tokenContract(asset)) return null
        val from = address(it.from) ?: return null
        val to = address(it.to) ?: return null
        val incoming = to.equals(me, ignoreCase = true)
        val out = from.equals(me, ignoreCase = true)
        if (!incoming && !out) return null
        val value = BigInteger(checkNotNull(it.value))
        if (value.signum() <= 0) return null
        return row(checkNotNull(it.hash), index(it.index) ?: return null, !incoming, asset,
            if (incoming) from else to, value, it)
    }

    private fun address(raw: String?): String? {
        raw ?: return null
        if (raw.equals(ZERO_ADDRESS, ignoreCase = true)) return ZERO_ADDRESS
        return when (val c = FlickCore.validateAddress(net.network, raw)) {
            is AddressCheck.Valid -> c.normalized
            else -> throw IllegalArgumentException("not an address")
        }
    }

    private fun index(v: Long?): Long? = v?.takeIf { it in 0..Int.MAX_VALUE.toLong() }

    private fun row(
        hash: String, logIndex: Long, out: Boolean, asset: AssetId, counterparty: String?, amount: BigInteger,
        it: Item, fee: BigInteger? = null,
    ): TxRow {
        require(TX_HASH.matches(hash)) { "not a tx hash" }
        val time = ts(it)
        val at = time ?: clock.nowMs()
        return TxRow(
            hash = hash, logIndex = logIndex, direction = if (out) Direction.OUT else Direction.IN, asset = asset,
            counterparty = counterparty, amount = amount, status = TxStatus.FINAL, block = it.block, fee = fee,
            createdAt = at, updatedAt = at, blockTime = time,
        )
    }

    private fun ts(it: Item): Long? {
        val t = it.time?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: return null
        val now = clock.nowMs()
        return if (t > now + FUTURE_MARGIN_MS) now else t
    }

    private suspend fun noteError(e: Throwable?) {
        repo.putMeta(META_ERR_AT, clock.nowMs().toString())
        repo.putMeta(META_ERR, e?.message ?: "error")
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
