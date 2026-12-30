package app.flickwallet.data.btc.electrum

import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CancellationException
import app.flickwallet.core.Network
import app.flickwallet.data.btc.BtcAddressBalance
import app.flickwallet.data.btc.BtcAddressCounts
import app.flickwallet.data.btc.BtcAddressStats
import app.flickwallet.data.btc.BtcIndexedUtxo
import app.flickwallet.data.btc.BtcIndexer
import app.flickwallet.data.btc.BtcIndexerException
import app.flickwallet.data.btc.BtcIo
import app.flickwallet.data.btc.BtcTx
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.json.jStr

class ElectrumIndexer(
    override val host: String,
    val port: Int,
    val tls: Boolean,
    pin: String?,
    private val network: Network,
    private val onCertChanged: (newSha256: String) -> Unit = {},
    callTimeoutMs: Long = 20_000,
    now: () -> Long = { System.nanoTime() / 1_000_000 },
    socketFactory: SocketFactory = SocketFactory.getDefault(),
    publicTrust: () -> X509TrustManager = { ElectrumConnection.platformTrustManager() },
    sslContext: () -> SSLContext = { SSLContext.getInstance("TLS") },
    plainAllowed: (String) -> Boolean = ElectrumAddress::plainTcpAllowed,
    private val maxHistory: Int = MAX_HISTORY,
    private val maxParents: Int = MAX_PARENTS,
) : BtcIndexer {
    private val connection = ElectrumConnection(
        host, port, tls, pin,
        callTimeoutMs = callTimeoutMs, now = now, socketFactory = socketFactory, publicTrust = publicTrust, sslContext = sslContext, plainAllowed = plainAllowed,
    )

    @Volatile private var stopped = false
    private val certToldOnce = AtomicBoolean(false)

    private val txCache = Lru<String, RawTx>(TX_CACHE)
    private val timeCache = Lru<Long, Long>(HEADER_CACHE)

    private val prevoutCache = Lru<String, BtcIo>(PREVOUT_CACHE)

    override val hasCounts: Boolean get() = true

    override suspend fun tipHeight(): Long = op {
        long(connection.call("blockchain.headers.subscribe")["height"]) ?: throw bad()
    }

    override suspend fun counts(address: String): BtcAddressCounts = op {
        val h = history(address)
        BtcAddressCounts(chain = h.count { it.height > 0 }, mempool = h.count { it.height <= 0 })
    }

    override suspend fun txCount(address: String): Int = counts(address).total

    override suspend fun scanStats(address: String): BtcAddressStats = op {
        val n = history(address).size
        if (n == 0) return@op BtcAddressStats(0, BtcAddressBalance(0, 0))
        val b = connection.call("blockchain.scripthash.get_balance", listOf(jStr(scripthash(address))))
        val confirmed = long(b["confirmed"])
        val unconfirmed = long(b["unconfirmed"])
        BtcAddressStats(n, if (confirmed != null && unconfirmed != null) BtcAddressBalance(confirmed, unconfirmed) else null)
    }

    override suspend fun txs(address: String, maxConfirmed: Int): List<BtcTx> = op {
        val h = history(address)
        val mempool = h.filter { it.height <= 0 }.reversed()
        val confirmed = h.filter { it.height > 0 }.reversed().sortedByDescending { it.height }.take(maxConfirmed.coerceAtLeast(0))
        val wanted = mempool + confirmed
        if (wanted.isEmpty()) return@op emptyList()
        val raws = rawTxs(wanted.map { it.txid })
        val prevouts = prevouts(raws.values.flatMap { t -> if (t.coinbase) emptyList() else t.inputs }, raws)
        val times = headerTimes(confirmed.map { it.height }.distinct())
        wanted.map { e ->
            val t = raws.getValue(e.txid)
            val ins = if (t.coinbase) emptyList() else t.inputs.map { i -> prevouts[outpoint(i)] ?: throw bad() }
            val outs = t.outputs.map { BtcIo(BtcScript.toAddress(it.script, network), it.valueSat) }
            fun total(l: List<BtcIo>) = try { l.fold(0L) { a, x -> Math.addExact(a, x.valueSat) } } catch (_: ArithmeticException) { throw bad() }
            val fee = if (t.coinbase) 0L else (total(ins) - total(outs)).also { if (it < 0) throw bad() }
            val confirmedAt = e.height.takeIf { it > 0 }
            BtcTx(t.txid, ins, outs, fee, confirmedAt, confirmedAt?.let { times[it] })
        }
    }

    override suspend fun utxos(address: String): List<BtcIndexedUtxo> = op {
        connection.call("blockchain.scripthash.listunspent", listOf(jStr(scripthash(address)))).arr.map { u ->
            val height = long(u["height"]) ?: throw bad()
            BtcIndexedUtxo(txid(u["tx_hash"]), long(u["tx_pos"])?.toInt() ?: throw bad(), long(u["value"]) ?: throw bad(), height.takeIf { it > 0 })
        }
    }

    override suspend fun feeEstimates(): Map<Int, Double> = op {
        val answers = connection.batch(FEE_TARGETS.map { "blockchain.estimatefee" to listOf<JsonValue>(JsonValue.Num(it.toString())) })
        FEE_TARGETS.zip(answers).mapNotNull { (target, r) ->
            val btcPerKvB = (r.getOrNull() as? JsonValue.Num)?.raw?.toBigDecimalOrNull() ?: return@mapNotNull null
            val satPerVb = btcPerKvB.multiply(java.math.BigDecimal(100_000)).toDouble()
            if (satPerVb > 0 && satPerVb.isFinite()) target to satPerVb else null
        }.toMap()
    }

    override suspend fun broadcast(rawHex: String): String = op {
        val answer = try {
            connection.call("blockchain.transaction.broadcast", listOf(jStr(rawHex)))
        } catch (e: ElectrumRpcException) {
            throw BtcIndexerException(refusal(e.message ?: "refused"), rejected = true, cause = e)
        }
        txid(answer)
    }

    override fun onNetworkBack() {
        connection.reset()
    }

    fun close() = connection.close()

    private class HistoryEntry(val txid: String, val height: Long)

    private suspend fun history(address: String): List<HistoryEntry> {
        val items = connection.call("blockchain.scripthash.get_history", listOf(jStr(scripthash(address)))).arr
        if (items.size > maxHistory) throw BtcIndexerException(HISTORY_TOO_LONG, serverError = true)
        return items.map { HistoryEntry(txid(it["tx_hash"]), long(it["height"]) ?: throw bad()) }
    }

    private fun scripthash(address: String) = BtcScript.scripthash(address, network)

    private fun outpoint(i: RawTxIn) = i.prevTxid + ":" + i.vout

    private suspend fun prevouts(inputs: List<RawTxIn>, known: Map<String, RawTx>): Map<String, BtcIo> {
        val out = HashMap<String, BtcIo>()
        val missing = LinkedHashMap<String, MutableList<RawTxIn>>()
        for (i in inputs) {
            val key = outpoint(i)
            if (key in out) continue
            val cached = prevoutCache.get(key)
            if (cached != null) out[key] = cached else missing.getOrPut(i.prevTxid) { ArrayList() }.add(i)
        }
        val fetch = missing.keys.filter { it !in known }
        if (fetch.size > maxParents) throw BtcIndexerException(TOO_MANY_INPUTS, serverError = true)
        val read = HashMap<String, RawTx>()
        for (chunk in fetch.chunked(BATCH)) read.putAll(fetchTxs(chunk))
        for ((id, spends) in missing) {
            val parent = known[id] ?: read.getValue(id)
            for (i in spends) {
                val o = parent.outputs.getOrNull(i.vout.toInt().takeIf { i.vout <= Int.MAX_VALUE } ?: -1) ?: throw bad()
                val io = BtcIo(BtcScript.toAddress(o.script, network), o.valueSat)
                out[outpoint(i)] = io
                prevoutCache.put(outpoint(i), io)
            }
        }
        return out
    }

    private suspend fun rawTxs(txids: List<String>): Map<String, RawTx> {
        val out = HashMap<String, RawTx>()
        val missing = ArrayList<String>()
        for (id in txids.distinct()) txCache.get(id)?.let { out[id] = it } ?: missing.add(id)
        for (chunk in missing.chunked(BATCH)) fetchTxs(chunk).forEach { (id, tx) -> txCache.put(id, tx); out[id] = tx }
        return out
    }

    private suspend fun fetchTxs(chunk: List<String>): Map<String, RawTx> {
        val out = HashMap<String, RawTx>()
        val answers = connection.batch(chunk.map { "blockchain.transaction.get" to listOf<JsonValue>(jStr(it)) })
        chunk.zip(answers).forEach { (id, r) ->
            val hex = r.getOrElse { throw bad(it) }.stringOrNull ?: throw bad()
            val tx = try {
                RawTx.parse(hex)
            } catch (e: IllegalArgumentException) {
                throw bad(e)
            }
            if (tx.txid != id) throw bad()
            out[id] = tx
        }
        return out
    }

    private suspend fun headerTimes(heights: List<Long>): Map<Long, Long> {
        val out = HashMap<Long, Long>()
        val missing = ArrayList<Long>()
        for (h in heights) timeCache.get(h)?.let { out[h] = it } ?: missing.add(h)
        for (chunk in missing.chunked(BATCH)) {
            val answers = connection.batch(chunk.map { "blockchain.block.header" to listOf<JsonValue>(JsonValue.Num(it.toString())) })
            chunk.zip(answers).forEach { (h, r) ->
                val hex = r.getOrElse { throw bad(it) }.stringOrNull ?: throw bad()
                val time = try {
                    BlockHeader.parse(hex).timeSec
                } catch (e: IllegalArgumentException) {
                    throw bad(e)
                }
                timeCache.put(h, time)
                out[h] = time
            }
        }
        return out
    }

    private suspend fun <T> op(block: suspend () -> T): T {
        if (stopped) throw certChanged()
        try {
            return block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: BtcIndexerException) {
            throw e
        } catch (e: ElectrumException) {
            throw when (e.kind) {
                ElectrumException.Kind.PIN_MISMATCH -> {
                    stopped = true
                    val sha = e.leafSha256
                    if (sha != null && certToldOnce.compareAndSet(false, true)) quietly { onCertChanged(sha) }
                    certChanged()
                }
                ElectrumException.Kind.SERVER, ElectrumException.Kind.NOT_TLS, ElectrumException.Kind.UNTRUSTED ->
                    BtcIndexerException(e.message ?: "bad answer", serverError = true, cause = e)
                else -> BtcIndexerException(ElectrumConnection.NO_ANSWER, unreachable = true, cause = e)
            }
        } catch (e: ElectrumRpcException) {
            throw BtcIndexerException("server error", serverError = true, cause = e)
        } catch (e: Exception) {
            throw bad(e)
        }
    }

    private fun certChanged() = BtcIndexerException(CERT_CHANGED, serverError = true)

    private fun bad(cause: Throwable? = null) = BtcIndexerException("bad answer", serverError = true, cause = cause)

    private fun long(v: JsonValue): Long? = (v as? JsonValue.Num)?.raw?.toLongOrNull()

    private fun txid(v: JsonValue): String {
        val s = v.stringOrNull?.lowercase() ?: throw bad()
        if (s.length != 64 || !s.all { it in '0'..'9' || it in 'a'..'f' }) throw bad()
        return s
    }

    private class Lru<K, V>(private val max: Int) {
        private val map = object : LinkedHashMap<K, V>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = size > max
        }

        @Synchronized fun get(k: K): V? = map[k]

        @Synchronized fun put(k: K, v: V) {
            map[k] = v
        }
    }

    companion object {
        const val CERT_CHANGED = "Its certificate changed"

        const val MAX_HISTORY = 10_000
        const val MAX_PARENTS = 20_000
        const val HISTORY_TOO_LONG = "Too much history: more than 10,000 transactions for one address"
        const val TOO_MANY_INPUTS = "Too many inputs to read: more than 20,000 parent transactions"
        val FEE_TARGETS = listOf(1, 2, 3, 6, 12, 25, 144)
        private const val TX_CACHE = 2_000
        private const val HEADER_CACHE = 5_000

        private const val PREVOUT_CACHE = 20_000
        private const val BATCH = 50
        private val HEX_RUN = Regex("[0-9a-fA-F]{100,}")

        internal fun refusal(message: String): String =
            message.map { if (it.isISOControl()) ' ' else it }.joinToString("")
                .replace(HEX_RUN, "[hex]")
                .replace(Regex(" {2,}"), " ")
                .trim()
                .take(300)
    }
}
