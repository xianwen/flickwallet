package app.flickwallet.data.price

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.update
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.net.HttpCall
import app.flickwallet.data.net.NetFailure
import app.flickwallet.data.rpc.Http
import app.flickwallet.data.store.PriceRow
import okhttp3.OkHttpClient
import okhttp3.Request

import app.flickwallet.data.net.FailureGate
import app.flickwallet.data.net.ResumeGrace
import app.flickwallet.data.net.SlowRule
enum class PricePair(val key: String) { BTC_USD("BTC/USD"), ETH_USD("ETH/USD"), TRX_USD("TRX/USD"), SOL_USD("SOL/USD"), BNB_USD("BNB/USD"), USDC_USD("USDC/USD"), USDT_USD("USDT/USD") }

data class PriceQuote(val answer: BigInteger, val updatedAtSec: Long)

interface PriceSource {
    val name: String
    suspend fun quote(pair: PricePair): PriceQuote?
}

data class PriceSourceStatus(
    val name: String,
    val ok: Boolean? = null,
    val latencyMs: Long? = null,
    val lastError: String? = null,
    val served: Set<PricePair> = emptySet(),
    val atMs: Long? = null,
    val pairs: Map<PricePair, PairStatus> = emptyMap(),
    val downPairs: Set<PricePair> = emptySet(),
    val slow: Boolean = false,
)

data class PairStatus(val ok: Boolean, val latencyMs: Long, val error: String?, val atMs: Long)

class PriceFeed(
    private val routes: Map<PricePair, List<PriceSource>>,
    private val save: suspend (PricePair, PriceRow) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val sourceTimeoutMs: Long = SOURCE_TIMEOUT_MS,
    private val grace: ResumeGrace = ResumeGrace.shared,
    private val countedPairs: Set<PricePair> = routes.keys,
) {
    private val lock = Any()
    @Volatile private var running: kotlinx.coroutines.Deferred<Map<PricePair, String?>>? = null

    val order: Map<PricePair, List<String>> = routes.mapValues { (_, l) -> l.map { it.name } }

    val sources: List<PriceSource> = routes.values.flatten().distinctBy { it.name }

    private val _status = kotlinx.coroutines.flow.MutableStateFlow(sources.map { PriceSourceStatus(it.name) })
    val status: kotlinx.coroutines.flow.StateFlow<List<PriceSourceStatus>> = _status

    private val slowRules = java.util.concurrent.ConcurrentHashMap<String, SlowRule>()
    private val gates = routes.flatMap { (pair, l) -> l.map { (it.name to pair) to FailureGate(grace, now) } }.toMap()

    private val sourcePairs: Map<String, Set<PricePair>> = sources.associate { s -> s.name to routes.filterValues { s in it }.keys.filterTo(LinkedHashSet()) { it in countedPairs } }

    private val pendingError = java.util.concurrent.ConcurrentHashMap<String, String>()

    suspend fun refresh(pairs: Collection<PricePair> = routes.keys): Map<PricePair, String?> {
        val mine = kotlinx.coroutines.CompletableDeferred<Map<PricePair, String?>>()
        val joined = synchronized(lock) { running?.takeIf { it.isActive } ?: run { running = mine; null } }
        if (joined != null) return joined.await()
        return try {
            val out = coroutineScope { pairs.map { p -> async { p to readPair(p) } }.awaitAll().toMap() }
            mine.complete(out)
            out
        } catch (e: Throwable) {
            mine.completeExceptionally(e)
            throw e
        } finally {
            synchronized(lock) { if (running === mine) running = null }
        }
    }

    suspend fun probe(name: String): PriceSourceStatus? {
        val s = sources.firstOrNull { it.name == name } ?: return null
        val pairs = routes.filterValues { s in it }.keys
        if (pairs.isEmpty()) return null
        coroutineScope { pairs.map { p -> async { ask(s, p) } }.awaitAll() }
        return _status.value.firstOrNull { it.name == name }
    }

    private suspend fun readPair(pair: PricePair): String? {
        for (s in routes[pair].orEmpty()) {
            val q = ask(s, pair) ?: continue
            save(pair, PriceRow(q.answer, DECIMALS, q.updatedAtSec, now()))
            return s.name
        }
        return null
    }

    private suspend fun ask(s: PriceSource, pair: PricePair): PriceQuote? {
        val gate = gates.getValue(s.name to pair)
        gate.begin()
        try {
            val start = now()
            var error: String? = null
            val q = try {
                withTimeoutOrNull(sourceTimeoutMs) { s.quote(pair) } ?: run { error = "no answer"; null }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = shortError(e)
                null
            }?.takeIf { it.answer > BigInteger.ZERO && it.answer <= MAX_ANSWER || run { error = "out of range"; false } }
            val ms = now() - start
            val at = now()
            val rateLimited = q == null && error == RATE_LIMITED
            when {
                q != null -> gate.success()
                !rateLimited -> if (gate.failure() && pair in countedPairs) pendingError[s.name] = error ?: "no answer"
            }
            if (pair !in countedPairs) {
                _status.update { list -> list.map { st -> if (st.name != s.name) st else st.copy(pairs = st.pairs + (pair to PairStatus(q != null, ms, error, at)), served = if (q != null) st.served + pair else st.served - pair) } }
                return q
            }
            val keepLatency = grace.active()
            val rule = slowRules.getOrPut(s.name) { SlowRule() }
            val slow = synchronized(rule) {
                if (q != null && !keepLatency) rule.record(ms)
                rule.slow
            }
            _status.update { list -> list.map { st ->
                if (st.name != s.name) st
                else {
                    val pairs = st.pairs + (pair to PairStatus(q != null, ms, error, at))
                    val served = if (q != null) st.served + pair else st.served - pair
                    settled(
                        when {
                            q != null -> st.copy(ok = true, latencyMs = if (keepLatency) st.latencyMs else ms, lastError = null, served = served, atMs = at, pairs = pairs, slow = slow)
                            rateLimited -> st.copy(ok = false, latencyMs = ms, lastError = error, served = served, atMs = at, pairs = pairs)
                            else -> st.copy(served = served, pairs = pairs)
                        },
                    )
                }
            } }
            return q
        } finally {
            if (gate.end()) _status.update { list -> list.map { st -> if (st.name == s.name) settled(st) else st } }
        }
    }

    private fun settled(st: PriceSourceStatus): PriceSourceStatus {
        val mine = sourcePairs[st.name].orEmpty()
        val down = mine.filter { gates[st.name to it]?.down == true }.toSet()
        val all = down.isNotEmpty() && down == mine
        return if (all) st.copy(ok = false, lastError = pendingError[st.name] ?: "no answer", downPairs = down) else st.copy(downPairs = down)
    }

    private fun shortError(e: Exception): String = when {
        e.message?.startsWith("HTTP ") == true -> e.message!!.take(8)
        e is IllegalStateException && e.message in KNOWN -> e.message!!
        e is NetFailure.Malformed -> BAD_ANSWER
        else -> "no answer"
    }
    companion object {
        const val DECIMALS = 8

        private val KNOWN = setOf("old answer", BAD_ANSWER)

        private const val RATE_LIMITED = "HTTP 429"

        const val BAD_ANSWER = "bad answer"

        const val SOURCE_TIMEOUT_MS = 3_000L

        val MAX_ANSWER: BigInteger = BigInteger.TEN.pow(7 + DECIMALS)

        fun answerOf(text: String): BigInteger? {
            val t = text.trim()
            if (!PLAIN.matches(t)) return null
            return runCatching { BigDecimal(t).setScale(DECIMALS, RoundingMode.HALF_UP).unscaledValue() }.getOrNull()?.takeIf { it > BigInteger.ZERO }
        }

        private val PLAIN = Regex("^[0-9]{1,8}(\\.[0-9]{1,18})?$")
    }
}

class ChainlinkSource(
    private val feeds: Map<PricePair, String>,
    private val read: suspend (feed: String) -> PriceQuote?,
) : PriceSource {
    override val name = "chainlink"
    override suspend fun quote(pair: PricePair): PriceQuote? = feeds[pair]?.let { read(it) }
}

abstract class HttpTickerSource(
    private val client: OkHttpClient?,
    private val now: () -> Long,
) : PriceSource {
    protected abstract fun url(pair: PricePair): String?
    protected abstract fun price(body: JsonValue, pair: PricePair): String?

    override suspend fun quote(pair: PricePair): PriceQuote? {
        val url = url(pair) ?: return null
        val text = get(url)
        val body = runCatching { JsonValue.parse(text) }.getOrNull() ?: throw NetFailure.Malformed(PriceFeed.BAD_ANSWER)
        val answer = price(body, pair)?.let { PriceFeed.answerOf(it) } ?: throw NetFailure.Malformed(PriceFeed.BAD_ANSWER)
        return PriceQuote(answer, now() / 1000)
    }

    private val http = HttpCall(client, now)

    private suspend fun get(url: String): String =
        http.exchange(Request.Builder().url(url).header("Accept", "application/json").build(), PriceFeed.SOURCE_TIMEOUT_MS, MAX_BYTES) { it.text() }

    private companion object {
        const val MAX_BYTES = 64L * 1024
    }
}

class CoinbaseSource(
    private val baseUrl: String = "https://api.coinbase.com",
    client: OkHttpClient? = null,
    now: () -> Long = System::currentTimeMillis,
) : HttpTickerSource(client, now) {
    override val name = "coinbase"

    override fun url(pair: PricePair) = PriceCatalog.of(pair).coinbaseProduct?.let { baseUrl.trimEnd('/') + "/v2/prices/$it/spot" }

    override fun price(body: JsonValue, pair: PricePair): String? = runCatching { body["data"]["amount"].string }.getOrNull()
}

class KrakenSource(
    private val baseUrl: String = "https://api.kraken.com",
    client: OkHttpClient? = null,
    now: () -> Long = System::currentTimeMillis,
) : HttpTickerSource(client, now) {
    override val name = "kraken"

    override fun url(pair: PricePair) = PriceCatalog.of(pair).krakenPair?.let { baseUrl.trimEnd('/') + "/0/public/Ticker?pair=$it" }

    override fun price(body: JsonValue, pair: PricePair): String? = runCatching {
        if (body["error"].arr.isNotEmpty()) return null
        body["result"][PriceCatalog.of(pair).krakenResultKey!!]["c"].arr[0].string
    }.getOrNull()
}
