package app.flickwallet.data.btc

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import app.flickwallet.data.json.JsonShapeException
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.net.HttpCall
import app.flickwallet.data.net.NetFailure
import app.flickwallet.data.rpc.Http
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

import app.flickwallet.data.net.ProviderHealth
import app.flickwallet.data.rpc.Clock
data class BtcIo(val address: String?, val valueSat: Long)

data class BtcTx(
    val txid: String,
    val inputs: List<BtcIo>,
    val outputs: List<BtcIo>,
    val feeSat: Long,
    val height: Long?,
    val timeSec: Long?,
)

data class BtcSkippedTx(val id: String, val confirmed: Boolean) {
    companion object {
        fun isTxid(s: String) = s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }

        fun hashId(text: String): String =
            "json-" + java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }
}

data class BtcHistory(val txs: List<BtcTx>, val skipped: List<BtcSkippedTx> = emptyList()) {
    val complete: Boolean get() = skipped.isEmpty()
}

data class BtcIndexedUtxo(val txid: String, val vout: Int, val valueSat: Long, val height: Long?)

enum class BtcTxState { MINED, MEMPOOL, UNKNOWN }

class BtcIndexerException(message: String, val retryAfterMs: Long? = null, val rejected: Boolean = false, val unreachable: Boolean = false, val serverError: Boolean = false, cause: Throwable? = null, val host: String? = null, val retryAfterGuessed: Boolean = false) : Exception(message, cause) {
    fun from(server: String): BtcIndexerException =
        if (host != null) this else BtcIndexerException(message ?: "", retryAfterMs, rejected, unreachable, serverError, cause, server, retryAfterGuessed)

    fun waiting(ms: Long): BtcIndexerException = BtcIndexerException(message ?: "", ms, rejected, unreachable, serverError, cause, host, retryAfterGuessed)
}

data class BtcAddressCounts(val chain: Int, val mempool: Int) {
    val total: Int get() = chain + mempool
}

data class BtcAddressBalance(val confirmedSat: Long, val mempoolSat: Long)

data class BtcAddressStats(val txCount: Int, val balance: BtcAddressBalance?)

interface BtcIndexer {
    val host: String
    suspend fun tipHeight(): Long

    suspend fun txCount(address: String): Int

    val hasCounts: Boolean get() = false

    suspend fun counts(address: String): BtcAddressCounts? = null

    suspend fun scanStats(address: String): BtcAddressStats = BtcAddressStats(txCount(address), null)

    suspend fun txs(address: String, maxConfirmed: Int = 200): List<BtcTx>

    suspend fun history(address: String, maxConfirmed: Int = 200): BtcHistory = BtcHistory(txs(address, maxConfirmed))

    suspend fun utxos(address: String): List<BtcIndexedUtxo>

    suspend fun feeEstimates(): Map<Int, Double>

    suspend fun broadcast(rawHex: String): String

    suspend fun txState(txid: String): BtcTxState? = null

    fun busyForMs(): Long = 0

    fun reject(host: String) {}

    fun onNetworkBack() {}

    val members: List<BtcIndexer> get() = listOf(this)

    fun health(host: String): ProviderHealth? = null
}

class FailoverIndexer(
    servers: List<BtcIndexer>,
    private val now: () -> Long = System::currentTimeMillis,
    private val holdMs: Long = 5 * 60_000L,
    private val hedgeMs: Long = HEDGE_MS,
    private val hasBudget: ((String) -> Boolean)? = null,
    private val serverHoldMs: Long = SERVER_HOLD_MS,
) : BtcIndexer {
    constructor(
        primary: BtcIndexer,
        fallback: BtcIndexer,
        now: () -> Long = System::currentTimeMillis,
        holdMs: Long = 5 * 60_000L,
        hedgeMs: Long = HEDGE_MS,
        hasBudget: ((String) -> Boolean)? = null,
        serverHoldMs: Long = SERVER_HOLD_MS,
    ) : this(listOf(primary, fallback), now, holdMs, hedgeMs, hasBudget, serverHoldMs)

    init {
        require(servers.size >= 2) { "a failover indexer needs at least two servers" }
    }

    override val members: List<BtcIndexer> = servers.toList()

    private val count = members.size
    private val all = members.indices.toList()

    private val downUntil = LongArray(count)

    private val healths = List(count) {
        ProviderHealth(object : Clock {
            override fun nowMs() = now()
            override fun monoMs() = now()
        })
    }

    override fun health(host: String) = members.indexOfFirst { it.host == host }.takeIf { it >= 0 }?.let { healths[it] }

    private val startedAt = LongArray(count)

    private val rateHeld = BooleanArray(count)

    private val unreachableStreak = IntArray(count)

    private val serverErrorStreak = IntArray(count)

    @Volatile private var inUse: Int? = null

    @Volatile private var lastResortAnswered: Int? = null

    private fun held(i: Int) = now() < downUntil[i]

    private fun firstFree() = all.firstOrNull { !held(it) } ?: 1

    fun roles(): List<BtcServerRole> {
        val use = inUse ?: firstFree()
        val until = downUntil[0].takeIf { held(0) }
        return members.mapIndexed { i, m -> BtcServerRole(m.host, i == use, until) }
    }

    override val host: String get() = members[inUse ?: lastResortAnswered ?: firstFree()].host

    val primaries: List<BtcIndexer> get() = members.take(COLD_RACE)

    val lastResorts: List<BtcIndexer> get() = members.drop(COLD_RACE)

    private val listedBy = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > PROVENANCE_MAX
    }

    private fun noteListed(server: BtcIndexer, txs: List<BtcTx>) {
        val i = members.indexOf(server).takeIf { it >= 0 } ?: return
        val bit = if (lastResort(i)) LISTED_BY_LAST_RESORT else LISTED_BY_FIRST
        synchronized(listedBy) { for (t in txs) listedBy[t.txid] = (listedBy[t.txid] ?: 0) or bit }
    }

    fun listedByLastResort(txid: String): Boolean = synchronized(listedBy) { (listedBy[txid] ?: 0) and LISTED_BY_LAST_RESORT != 0 }

    fun listedByPublic(txid: String): Boolean = synchronized(listedBy) { (listedBy[txid] ?: 0) != 0 }

    internal val lastResortAsks = AskHolds(now)

    fun busyUntilMs(): Long? =
        if (all.all { held(it) } && all.any { rateHeld[it] }) all.minOf { downUntil[it] } else null

    override fun busyForMs(): Long = maxOf(busyUntilMs()?.minus(now()) ?: 0L, members.minOf { it.busyForMs() })

    override fun reject(host: String) {
        val i = members.indexOfFirst { it.host == host }.takeIf { it >= 0 } ?: return
        noteFailure(i, BtcIndexerException("bad answer from $host", serverError = true), health = false)
    }

    override fun onNetworkBack() {
        healths.forEach { it.reset() }
        for (i in all) {
            if (unreachableStreak[i] > 0 && !rateHeld[i] && serverErrorStreak[i] == 0) downUntil[i] = 0L
            unreachableStreak[i] = 0
        }
        members.forEach { it.onNetworkBack() }
    }

    private fun noteFailure(i: Int, e: Throwable, health: Boolean = true) {
        val rate = e is BtcIndexerException && !e.unreachable && e.retryAfterMs != null
        if (health) healths[i].onFailure(e, breaker = !rate)
        val hold = when {
            rate -> (e as BtcIndexerException).retryAfterMs!!.coerceIn(RATE_HOLD_MIN_MS, RATE_HOLD_MAX_MS)
            e is BtcIndexerException && e.serverError -> {
                serverErrorStreak[i]++
                (serverHoldMs shl (serverErrorStreak[i] - 1).coerceAtMost(10)).coerceAtMost(maxOf(serverHoldMs, MAX_HOLD_MS))
            }
            e !is BtcIndexerException || e.unreachable -> {
                unreachableStreak[i]++
                (holdMs shl (unreachableStreak[i] - 1).coerceAtMost(10)).coerceAtMost(maxOf(holdMs, MAX_HOLD_MS))
            }
            else -> return
        }
        downUntil[i] = now() + hold
        rateHeld[i] = rate
        if (inUse == i) inUse = null
        if (lastResortAnswered == i) lastResortAnswered = null
    }

    private fun noteSuccess(i: Int) {
        healths[i].onSuccess((now() - startedAt[i]).coerceAtLeast(0))
        unreachableStreak[i] = 0
        serverErrorStreak[i] = 0
        downUntil[i] = 0L
        rateHeld[i] = false
    }

    private fun routable(e: Throwable) = e !is BtcIndexerException || e.unreachable || e.retryAfterMs != null || e.serverError

    private fun lastResort(i: Int) = i >= COLD_RACE

    private suspend fun <T> race(block: suspend (BtcIndexer) -> T): T = kotlinx.coroutines.coroutineScope {
        val notHeld = all.filter { !held(it) }
        if (notHeld.isEmpty()) {
            val t = now()
            val rate = all.filter { rateHeld[it] }.minOfOrNull { downUntil[it] - t }
            if (rate != null) throw BtcIndexerException("HTTP 429 (held)", retryAfterMs = rate.coerceAtLeast(1_000))
        }
        val free = notHeld.ifEmpty { listOf(all.minBy { downUntil[it] }) }
        val budgeted = inUse?.takeIf { it in free }?.let { u ->
            val other = free.firstOrNull { it != u && !lastResort(it) }
            if (hasBudget != null && other != null && !hasBudget.invoke(members[u].host) && hasBudget.invoke(members[other].host)) other else u
        }
        val use = budgeted
        val order = (if (use == null) free else listOf(use) + free.filter { it != use }) + all.filter { it !in free && notHeld.isNotEmpty() }
        val coldStart = if (use == null) free.count { !lastResort(it) }.coerceAtLeast(1) else 1
        val results = kotlinx.coroutines.channels.Channel<Pair<Int, Result<T>>>(count)
        val jobs = ArrayList<kotlinx.coroutines.Job>()
        fun start(i: Int) {
            startedAt[i] = now()
            jobs += launch { results.send(i to runCatching { block(members[i]) }) }
        }
        var started = 0
        repeat(coldStart) { start(order[started++]) }
        var finished = 0
        var last: Throwable? = null
        while (true) {
            val hedge = started < order.size && order[started] in free
            val next = if (hedge) kotlinx.coroutines.withTimeoutOrNull(hedgeMs) { results.receive() } else results.receive()
            if (next == null) {
                start(order[started++])
                continue
            }
            finished++
            val (i, r) = next
            val e = r.exceptionOrNull()
            if (e == null) {
                inUse = if (lastResort(i)) null else i
                lastResortAnswered = if (lastResort(i)) i else null
                noteSuccess(i)
                jobs.forEach { it.cancel() }
                @Suppress("UNCHECKED_CAST")
                return@coroutineScope r.getOrThrow() as T
            }
            if (e is CancellationException) throw e
            noteFailure(i, e)
            if (last == null || (e as? BtcIndexerException)?.retryAfterMs != null) last = e
            if (!routable(e)) {
                jobs.forEach { it.cancel() }
                throw e
            }
            val rateLimited = (last as? BtcIndexerException)?.retryAfterMs != null
            if (started < order.size && !(rateLimited && order[started] !in free)) {
                start(order[started++])
                continue
            }
            if (finished >= started) throw last!!
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException()
    }

    override suspend fun tipHeight(): Long = race { it.tipHeight() }
    override suspend fun txCount(address: String): Int = race { it.txCount(address) }
    override val hasCounts: Boolean get() = members.all { it.hasCounts }
    override suspend fun counts(address: String): BtcAddressCounts? = race { it.counts(address) }
    override suspend fun scanStats(address: String): BtcAddressStats = race { it.scanStats(address) }
    override suspend fun txs(address: String, maxConfirmed: Int): List<BtcTx> = race { m -> m.txs(address, maxConfirmed).also { noteListed(m, it) } }

    override suspend fun history(address: String, maxConfirmed: Int): BtcHistory {
        val first = race { m -> m.history(address, maxConfirmed).also { noteListed(m, it.txs) } }
        if (first.complete) return first
        val other = 1 - (inUse ?: return first)
        if (held(other)) return first
        startedAt[other] = now()
        val second = try {
            members[other].history(address, maxConfirmed).also { noteSuccess(other); noteListed(members[other], it.txs) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            noteFailure(other, e)
            return first
        }
        return if (second.skipped.size < first.skipped.size) second else first
    }

    override suspend fun utxos(address: String): List<BtcIndexedUtxo> = race { it.utxos(address) }
    override suspend fun feeEstimates(): Map<Int, Double> = race { it.feeEstimates() }

    override suspend fun broadcast(rawHex: String): String {
        val first = inUse ?: firstFree()
        val order = listOf(first) + all.filter { it != first }
        for ((n, i) in order.withIndex()) {
            startedAt[i] = now()
            try {
                return members[i].broadcast(rawHex).also { healths[i].onSuccess((now() - startedAt[i]).coerceAtLeast(0)) }
            } catch (e: BtcIndexerException) {
                if (!routable(e) || n == order.lastIndex) throw e.from(members[i].host)
                noteFailure(i, e)
            }
        }
        throw IllegalStateException()
    }


    internal companion object {
        private const val RATE_HOLD_MIN_MS = 10_000L
        const val RATE_HOLD_MAX_MS = 300_000L

        const val MAX_HOLD_MS = 60 * 60_000L

        const val SERVER_HOLD_MS = 60_000L

        const val HEDGE_MS = 2_500L

        const val COLD_RACE = 2

        const val PROVENANCE_MAX = 4_096
        private const val LISTED_BY_FIRST = 1
        private const val LISTED_BY_LAST_RESORT = 2

        const val LAST_RESORT_ASK_MS = 15 * 60_000L
        const val LAST_RESORT_ASK_MAX_MS = 4 * 60 * 60_000L
    }
}

class EsploraIndexer(
    private val baseUrl: String,
    private val client: OkHttpClient? = null,
    private val timeoutMs: Long = 20_000,
    private val nextPage: (suspend (host: String) -> Unit)? = null,
    now: (() -> Long)? = null,
) : BtcIndexer {
    override val host: String get() = baseUrl.toHttpUrl().host

    private val http = now?.let { HttpCall(client, it) } ?: HttpCall(client)

    private suspend fun request(path: String, post: String? = null): String {
        val url = baseUrl.trimEnd('/') + path
        val builder = Request.Builder().url(url)
        if (post != null) builder.post(post.toRequestBody("text/plain".toMediaType()))
        return try {
            http.exchange(builder.build(), timeoutMs, MAX_BYTES) { it.text() }
        } catch (e: NetFailure) {
            throw failure(e)
        }
    }

    private fun failure(e: NetFailure): BtcIndexerException = when (e) {
        is NetFailure.RateLimited -> BtcIndexerException("HTTP 429", e.retryAfterMs ?: DEFAULT_429_MS, cause = e, retryAfterGuessed = e.retryAfterMs == null)
        is NetFailure.Refused -> BtcIndexerException("HTTP ${e.status}: ${e.body.take(120)}", rejected = e.status == 400, serverError = e.status != 400 && e.status != 404, cause = e)
        is NetFailure.Server -> BtcIndexerException("HTTP ${e.status}: ${e.body.take(120)}", serverError = true, cause = e)
        is NetFailure.Timeout, is NetFailure.Unreachable -> BtcIndexerException(e.message ?: "network error", unreachable = true, cause = e)
        is NetFailure.TooLarge, is NetFailure.Malformed -> BtcIndexerException(e.message ?: "bad answer", serverError = true, cause = e)
    }

    private suspend fun json(path: String): JsonValue = request(path).let {
        try {
            JsonValue.parse(it)
        } catch (e: Exception) {
            throw BtcIndexerException("bad JSON from $path", serverError = true, cause = NetFailure.Malformed("bad JSON from $path", e))
        }
    }

    override suspend fun tipHeight(): Long = request("/blocks/tip/height").trim().toLongOrNull() ?: throw BtcIndexerException("bad tip height", serverError = true, cause = NetFailure.Malformed("bad tip height"))

    override suspend fun txCount(address: String): Int = requireNotNull(counts(address)).total

    override val hasCounts: Boolean get() = true

    override suspend fun counts(address: String): BtcAddressCounts {
        val a = json("/address/$address")
        return BtcAddressCounts(EsploraJson.int(a["chain_stats"]["tx_count"]), EsploraJson.int(a["mempool_stats"]["tx_count"]))
    }

    override suspend fun scanStats(address: String): BtcAddressStats {
        val a = json("/address/$address")
        val c = a["chain_stats"]
        val m = a["mempool_stats"]
        val count = EsploraJson.int(c["tx_count"]) + EsploraJson.int(m["tx_count"])
        fun net(x: JsonValue): Long? {
            val f = EsploraJson.long(x["funded_txo_sum"]) ?: return null
            val sp = EsploraJson.long(x["spent_txo_sum"]) ?: return null
            return f - sp
        }
        val confirmed = net(c)
        val mempool = net(m)
        return BtcAddressStats(count, if (confirmed != null && mempool != null) BtcAddressBalance(confirmed, mempool) else null)
    }

    override suspend fun txs(address: String, maxConfirmed: Int): List<BtcTx> {
        val h = history(address, maxConfirmed)
        if (!h.complete) throw JsonShapeException("unreadable transaction ${h.skipped.first().id}")
        return h.txs
    }

    override suspend fun history(address: String, maxConfirmed: Int): BtcHistory {
        val first = json("/address/$address/txs").arr
        val items = first.toMutableList()
        var confirmed = first.count(EsploraJson::confirmed)
        var last = EsploraJson.cursor(first, chain = false)
        while (last != null && confirmed in 25 until maxConfirmed) {
            nextPage?.invoke(host)
            val page = json("/address/$address/txs/chain/$last").arr
            if (page.isEmpty()) break
            items += page
            confirmed += page.size
            last = EsploraJson.cursor(page, chain = true)
            if (page.size < 25) break
        }
        return EsploraJson.history(items)
    }

    override suspend fun utxos(address: String): List<BtcIndexedUtxo> = json("/address/$address/utxo").arr.map(EsploraJson::utxo)

    override suspend fun feeEstimates(): Map<Int, Double> =
        json("/fee-estimates").obj.mapNotNull { (k, v) -> k.toIntOrNull()?.let { it to EsploraJson.double(v) } }.toMap()

    override suspend fun broadcast(rawHex: String): String = request("/tx", post = rawHex).trim()

    override suspend fun txState(txid: String): BtcTxState = try {
        if (json("/tx/$txid/status")["confirmed"] == JsonValue.Bool(true)) BtcTxState.MINED else BtcTxState.MEMPOOL
    } catch (e: BtcIndexerException) {
        val refused = e.cause as? NetFailure.Refused
        if (refused?.status == 404 && refused.body.contains("not found", ignoreCase = true)) BtcTxState.UNKNOWN else throw e
    }

    internal companion object {
        const val DEFAULT_429_MS = 10_000L

        private const val MAX_BYTES = HttpCall.DEFAULT_MAX_BYTES
    }
}

object EsploraJson {
    fun int(v: JsonValue): Int = (v as? JsonValue.Num)?.raw?.toIntOrNull() ?: 0
    fun long(v: JsonValue): Long? = (v as? JsonValue.Num)?.raw?.toLongOrNull()
    fun double(v: JsonValue): Double = (v as? JsonValue.Num)?.raw?.toDoubleOrNull() ?: 0.0

    fun tx(v: JsonValue): BtcTx {
        val status = v["status"]
        val confirmed = status["confirmed"] == JsonValue.Bool(true)
        return BtcTx(
            txid = v["txid"].string,
            inputs = v["vin"].arr.map { i -> BtcIo(i["prevout"]["scriptpubkey_address"].stringOrNull, long(i["prevout"]["value"]) ?: 0) },
            outputs = v["vout"].arr.map { o -> BtcIo(o["scriptpubkey_address"].stringOrNull, long(o["value"]) ?: 0) },
            feeSat = long(v["fee"]) ?: 0,
            height = if (confirmed) long(status["block_height"]) else null,
            timeSec = if (confirmed) long(status["block_time"]) else null,
        )
    }

    fun confirmed(v: JsonValue): Boolean =
        ((v as? JsonValue.Obj)?.fields?.get("status") as? JsonValue.Obj)?.fields?.get("confirmed") == JsonValue.Bool(true)

    private fun txidOf(v: JsonValue): String? = (v as? JsonValue.Obj)?.fields?.get("txid")?.stringOrNull

    fun cursor(page: List<JsonValue>, chain: Boolean): String? =
        (if (chain) page else page.filter { confirmed(it) }).asReversed().firstNotNullOfOrNull { txidOf(it) }

    fun history(items: List<JsonValue>): BtcHistory {
        val txs = ArrayList<BtcTx>()
        val skipped = ArrayList<BtcSkippedTx>()
        for (v in items) {
            try {
                txs += tx(v)
            } catch (_: JsonShapeException) {
                skipped += BtcSkippedTx(skipId(v), confirmed(v))
            }
        }
        val read = txs.distinctBy { it.txid }
        val ids = read.map { it.txid }.toSet()
        return BtcHistory(read, skipped.distinctBy { it.id }.filter { it.id !in ids })
    }

    fun skipId(v: JsonValue): String = txidOf(v)?.lowercase()?.takeIf { BtcSkippedTx.isTxid(it) } ?: BtcSkippedTx.hashId(v.toString())

    fun utxo(v: JsonValue): BtcIndexedUtxo {
        val status = v["status"]
        val confirmed = status["confirmed"] == JsonValue.Bool(true)
        return BtcIndexedUtxo(v["txid"].string, int(v["vout"]), long(v["value"]) ?: 0, if (confirmed) long(status["block_height"]) else null)
    }
}

internal class AskHolds(private val now: () -> Long) {
    private class Hold(val until: Long, val wait: Long)

    private val holds = HashMap<String, Hold>()

    @Synchronized fun mayAsk(txid: String): Boolean = holds[txid]?.let { now() >= it.until } ?: true

    @Synchronized fun answered(txid: String) {
        val t = now()
        holds.values.removeAll { t >= it.until + FailoverIndexer.LAST_RESORT_ASK_MAX_MS }
        val wait = holds[txid]?.let { minOf(it.wait * 2, FailoverIndexer.LAST_RESORT_ASK_MAX_MS) } ?: FailoverIndexer.LAST_RESORT_ASK_MS
        holds[txid] = Hold(t + wait, wait)
    }
}
