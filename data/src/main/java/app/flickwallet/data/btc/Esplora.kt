package app.flickwallet.data.btc

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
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

data class BtcIndexedUtxo(val txid: String, val vout: Int, val valueSat: Long, val height: Long?)

class BtcIndexerException(message: String, val retryAfterMs: Long? = null, val rejected: Boolean = false, val unreachable: Boolean = false, val serverError: Boolean = false, cause: Throwable? = null, val host: String? = null, val retryAfterGuessed: Boolean = false) : Exception(message, cause) {
    fun from(server: String): BtcIndexerException =
        if (host != null) this else BtcIndexerException(message ?: "", retryAfterMs, rejected, unreachable, serverError, cause, server, retryAfterGuessed)

    fun waiting(ms: Long): BtcIndexerException = BtcIndexerException(message ?: "", ms, rejected, unreachable, serverError, cause, host, retryAfterGuessed)
}

data class BtcAddressCounts(val chain: Int, val mempool: Int) {
    val total: Int get() = chain + mempool
}

interface BtcIndexer {
    val host: String
    suspend fun tipHeight(): Long

    suspend fun txCount(address: String): Int

    val hasCounts: Boolean get() = false

    suspend fun counts(address: String): BtcAddressCounts? = null

    suspend fun txs(address: String, maxConfirmed: Int = 200): List<BtcTx>
    suspend fun utxos(address: String): List<BtcIndexedUtxo>

    suspend fun feeEstimates(): Map<Int, Double>

    suspend fun broadcast(rawHex: String): String

    fun busyForMs(): Long = 0

    fun reject(host: String) {}

    fun onNetworkBack() {}

    val members: List<BtcIndexer> get() = listOf(this)

    fun health(host: String): ProviderHealth? = null
}

class FailoverIndexer(
    private val primary: BtcIndexer,
    private val fallback: BtcIndexer,
    private val now: () -> Long = System::currentTimeMillis,
    private val holdMs: Long = 5 * 60_000L,
    private val hedgeMs: Long = HEDGE_MS,
    private val hasBudget: ((String) -> Boolean)? = null,
    private val serverHoldMs: Long = SERVER_HOLD_MS,
) : BtcIndexer {
    override val members: List<BtcIndexer> get() = listOf(primary, fallback)

    private val downUntil = longArrayOf(0L, 0L)

    private val healths = List(2) {
        ProviderHealth(object : Clock {
            override fun nowMs() = now()
            override fun monoMs() = now()
        })
    }

    override fun health(host: String) = members.indexOfFirst { it.host == host }.takeIf { it >= 0 }?.let { healths[it] }

    private val startedAt = longArrayOf(0L, 0L)

    private val rateHeld = booleanArrayOf(false, false)

    private val unreachableStreak = intArrayOf(0, 0)

    private val serverErrorStreak = intArrayOf(0, 0)

    @Volatile private var inUse: Int? = null

    private fun held(i: Int) = now() < downUntil[i]

    fun roles(): List<BtcServerRole> {
        val use = inUse ?: if (held(0)) 1 else 0
        val until = downUntil[0].takeIf { held(0) }
        return members.mapIndexed { i, m -> BtcServerRole(m.host, i == use, until) }
    }

    override val host: String get() = members[inUse ?: if (held(0)) 1 else 0].host

    fun busyUntilMs(): Long? =
        if (held(0) && held(1) && (rateHeld[0] || rateHeld[1])) minOf(downUntil[0], downUntil[1]) else null

    override fun busyForMs(): Long = maxOf(busyUntilMs()?.minus(now()) ?: 0L, members.minOf { it.busyForMs() })

    override fun reject(host: String) {
        val i = members.indexOfFirst { it.host == host }.takeIf { it >= 0 } ?: return
        noteFailure(i, BtcIndexerException("bad answer from $host", serverError = true), health = false)
    }

    override fun onNetworkBack() {
        healths.forEach { it.reset() }
        for (i in 0..1) {
            if (unreachableStreak[i] > 0 && !rateHeld[i] && serverErrorStreak[i] == 0) downUntil[i] = 0L
            unreachableStreak[i] = 0
        }
        members.forEach { it.onNetworkBack() }
    }

    private fun noteFailure(i: Int, e: Throwable, health: Boolean = true) {
        val rate = e is BtcIndexerException && !e.unreachable && e.retryAfterMs != null
        if (health) healths[i].onFailure(e.message ?: e.javaClass.simpleName, breaker = !rate)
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
    }

    private fun noteSuccess(i: Int) {
        healths[i].onSuccess((now() - startedAt[i]).coerceAtLeast(0))
        unreachableStreak[i] = 0
        serverErrorStreak[i] = 0
        downUntil[i] = 0L
        rateHeld[i] = false
    }

    private fun routable(e: Throwable) = e !is BtcIndexerException || e.unreachable || e.retryAfterMs != null || e.serverError

    private suspend fun <T> race(block: suspend (BtcIndexer) -> T): T = kotlinx.coroutines.coroutineScope {
        val notHeld = listOf(0, 1).filter { !held(it) }
        if (notHeld.isEmpty()) {
            val t = now()
            val rate = listOf(0, 1).filter { rateHeld[it] }.minOfOrNull { downUntil[it] - t }
            if (rate != null) throw BtcIndexerException("HTTP 429 (held)", retryAfterMs = rate.coerceAtLeast(1_000))
        }
        val free = notHeld.ifEmpty { listOf(listOf(0, 1).minBy { downUntil[it] }) }
        val budgeted = inUse?.takeIf { it in free }?.let { u ->
            val other = free.firstOrNull { it != u }
            if (hasBudget != null && other != null && !hasBudget.invoke(members[u].host) && hasBudget.invoke(members[other].host)) other else u
        }
        val use = budgeted
        val order = (if (use == null) free else listOf(use) + free.filter { it != use }) + listOf(0, 1).filter { it !in free && notHeld.isNotEmpty() }
        val coldStart = if (use == null) free.size.coerceAtLeast(1) else 1
        val results = kotlinx.coroutines.channels.Channel<Pair<Int, Result<T>>>(2)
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
                inUse = i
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
    override suspend fun txs(address: String, maxConfirmed: Int): List<BtcTx> = race { it.txs(address, maxConfirmed) }
    override suspend fun utxos(address: String): List<BtcIndexedUtxo> = race { it.utxos(address) }
    override suspend fun feeEstimates(): Map<Int, Double> = race { it.feeEstimates() }

    override suspend fun broadcast(rawHex: String): String {
        val first = inUse ?: if (held(0)) 1 else 0
        startedAt[first] = now()
        return try {
            members[first].broadcast(rawHex).also { healths[first].onSuccess((now() - startedAt[first]).coerceAtLeast(0)) }
        } catch (e: BtcIndexerException) {
            if (!routable(e)) throw e.from(members[first].host)
            noteFailure(first, e)
            try {
                members[1 - first].broadcast(rawHex)
            } catch (x: BtcIndexerException) {
                throw x.from(members[1 - first].host)
            }
        }
    }


    internal companion object {
        private const val RATE_HOLD_MIN_MS = 10_000L
        const val RATE_HOLD_MAX_MS = 300_000L

        const val MAX_HOLD_MS = 60 * 60_000L

        const val SERVER_HOLD_MS = 60_000L

        const val HEDGE_MS = 2_500L
    }
}

class EsploraIndexer(
    private val baseUrl: String,
    private val client: OkHttpClient = Http.client,
    private val timeoutMs: Long = 20_000,
    private val nextPage: (suspend (host: String) -> Unit)? = null,
) : BtcIndexer {
    override val host: String get() = baseUrl.toHttpUrl().host

    private val http = HttpCall(client)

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

    override suspend fun txs(address: String, maxConfirmed: Int): List<BtcTx> {
        val first = json("/address/$address/txs").arr.map(EsploraJson::tx)
        val out = first.toMutableList()
        var confirmed = first.count { it.height != null }
        var last = first.lastOrNull { it.height != null }?.txid
        while (last != null && confirmed in 25 until maxConfirmed) {
            nextPage?.invoke(host)
            val page = json("/address/$address/txs/chain/$last").arr.map(EsploraJson::tx)
            if (page.isEmpty()) break
            out += page
            confirmed += page.size
            last = page.last().txid
            if (page.size < 25) break
        }
        return out.distinctBy { it.txid }
    }

    override suspend fun utxos(address: String): List<BtcIndexedUtxo> = json("/address/$address/utxo").arr.map(EsploraJson::utxo)

    override suspend fun feeEstimates(): Map<Int, Double> =
        json("/fee-estimates").obj.mapNotNull { (k, v) -> k.toIntOrNull()?.let { it to EsploraJson.double(v) } }.toMap()

    override suspend fun broadcast(rawHex: String): String = request("/tx", post = rawHex).trim()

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

    fun utxo(v: JsonValue): BtcIndexedUtxo {
        val status = v["status"]
        val confirmed = status["confirmed"] == JsonValue.Bool(true)
        return BtcIndexedUtxo(v["txid"].string, int(v["vout"]), long(v["value"]) ?: 0, if (confirmed) long(status["block_height"]) else null)
    }
}
