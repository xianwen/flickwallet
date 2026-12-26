package app.flickwallet.data.rpc

import java.io.InputStream
import kotlinx.coroutines.CancellationException
import app.flickwallet.sync.provider.BatchProtocol
import app.flickwallet.sync.provider.BatchProvider
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.model.EndpointConfig
import app.flickwallet.data.net.HeadTracker
import app.flickwallet.data.send.CheckedTx

import app.flickwallet.core.ChainKind
import app.flickwallet.data.net.BatchExchange
import app.flickwallet.data.net.NetFailure
import app.flickwallet.data.net.PostRequest
import app.flickwallet.data.net.ResumeGrace
import app.flickwallet.sync.provider.Attempt
sealed interface BroadcastResult {
    data class Accepted(val hash: String) : BroadcastResult

    data class Rejected(val code: Long, val message: String) : BroadcastResult

    data object NoAnswer : BroadcastResult
}

interface JsonRpcRules {
    val chain: ChainKind

    val requireIdentityForReads: Boolean get() = false
    val minimumRefusals: Int get() = 1

    val blockMs: Long

    val maxAheadBlocks: Long

    fun isRateLimit(e: RpcResult.Err): Boolean

    fun failsOver(e: RpcResult.Err): Boolean

    fun refusesQuery(e: RpcResult.Err): Boolean

    fun broadcastCall(tx: CheckedTx): RpcCall

    fun txId(tx: CheckedTx): String

    fun accepts(result: JsonValue, txId: String): Boolean

    fun provesNothing(e: RpcResult.Err): Boolean
}

class RpcIdentity(val call: RpcCall, val matches: (JsonValue) -> Boolean?)

open class JsonRpcPool(
    private val rules: JsonRpcRules,
    endpoints: List<EndpointConfig>,
    private val transport: HttpTransport,
    private val clock: Clock = Clock.System,
    private val readTimeoutMs: Long = 6_000,
    private val broadcastTimeoutMs: Long = 10_000,
    private val random: kotlin.random.Random = kotlin.random.Random.Default,
    private val grace: ResumeGrace = ResumeGrace.shared,
) {
    @Volatile
    var states: List<EndpointState> = endpoints.map { EndpointState(it, clock, random, grace) }
        private set

    internal val routes = BatchProvider(
        { states }, Wire(rules, transport, clock), clock, rules.requireIdentityForReads,
        EndpointState.PROBE_EVERY_MS, readTimeoutMs, broadcastTimeoutMs,
    )

    fun replaceEndpoints(endpoints: List<EndpointConfig>) {
        val old = states.associateBy { it.config }
        states = endpoints.map { old[it] ?: EndpointState(it, clock, random, grace) }
    }

    fun ranked(): List<EndpointState> = routes.ranked()

    fun allDown(): Boolean = states.isNotEmpty() && states.all { it.health.down || it.wrongChain }

    fun nextTryAtMs(): Long = routes.nextTry()

    suspend fun checkIdentity(identity: RpcIdentity) = routes.identify(identity.call) { s, result ->
        val answer = result as? RpcResult.Ok ?: return@identify
        val ours = identity.matches(answer.value) ?: return@identify
        s.wrongChain = !ours
        s.chainChecked = true
    }

    suspend fun call(call: RpcCall): JsonValue =
        batch(listOf(call)).single().valueOrThrow()

    suspend fun batch(calls: List<RpcCall>): List<RpcResult> = routes.read(calls).second

    suspend fun broadcast(tx: CheckedTx): BroadcastResult {
        val id = rules.txId(tx)
        val answers = broadcastAnswers(tx)?.map { if (it is RpcResult.Err && it.code == RpcCodec.MISSING_RESULT) null else it } ?: return BroadcastResult.NoAnswer
        if (answers.any { a -> a is RpcResult.Ok && rules.accepts(a.value, id) }) {
            return BroadcastResult.Accepted(id)
        }
        val errors = answers.filterIsInstance<RpcResult.Err>().filterNot { rules.provesNothing(it) }
        if (errors.size == answers.size && errors.size >= rules.minimumRefusals) {
            val e = errors.first()
            return BroadcastResult.Rejected(e.code, e.message)
        }
        return BroadcastResult.NoAnswer
    }

    suspend fun broadcastAnswers(tx: CheckedTx): List<RpcResult?>? {
        require(tx.chain == rules.chain) { "a ${tx.chain} tx sent to a ${rules.chain} pool" }
        return routes.deliver { rules.broadcastCall(tx) }
    }

    suspend fun probeEach(calls: List<RpcCall>) = routes.probe(calls)

    fun configuredCount(): Int = routes.configured()

    suspend fun batchEach(calls: List<RpcCall>): List<List<RpcResult>?> = routes.quorum(calls)

    val heads = HeadTracker(rules.maxAheadBlocks, rules.blockMs, clock, health = { id -> states.firstOrNull { it.config.id == id }?.health })

    fun noteHead(endpointId: String, head: Long): Boolean = heads.offer(endpointId, head)

    fun onNetworkBack() = states.forEach { it.onNetworkBack() }
}

private class Wire(
    private val rules: JsonRpcRules,
    private val transport: HttpTransport,
    private val clock: Clock,
) : BatchProtocol<EndpointState, RpcCall, RpcResult> {
    override fun node(peer: EndpointState) = peer.route
    override fun method(request: RpcCall) = request.method
    override fun blocked(until: Long) = RpcException.AllBackingOff(until)
    override fun failed(last: Throwable?) = RpcException.AllFailed(last)
    override fun isLimit(error: Throwable?) = error is RpcException.RateLimited
    override fun window(error: Throwable?) = (error as? RpcException.WindowFull)?.waitMs
    override fun noWindow(wait: Long) = RpcException.WindowFull(wait)

    override fun validate(peer: EndpointState, answers: List<RpcResult>) {
        if (answers.any { it is RpcResult.Err && rules.isRateLimit(it) }) {
            peer.onRateLimited(null)
            throw RpcException.RateLimited(null)
        }
        answers.firstOrNull { it is RpcResult.Err && rules.failsOver(it) }?.let { e ->
            e as RpcResult.Err
            throw RpcException.Rpc(e.code, e.message)
        }
    }

    override suspend fun measure(peer: EndpointState, body: suspend () -> List<RpcResult>) = peer.health.attempt {
        val start = clock.monoMs()
        try {
            body().also { peer.onSuccess(clock.monoMs() - start) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: RpcException.RateLimited) {
            throw e
        } catch (e: RpcException.WindowFull) {
            throw e
        } catch (e: Throwable) {
            peer.onFailure(e)
            throw e
        }
    }

    override suspend fun exchange(
        attempt: Attempt<EndpointState>, requests: List<RpcCall>, first: Long, timeout: Long,
    ): List<RpcResult> {
        val peer = attempt.peer
        val body = RpcCodec.encode(requests, first, batch = requests.size > 1)
        val methods = requests.map { it.method }
        val decode: (Int, Long?, InputStream) -> Map<Long, RpcResult> = { status, retryAfter, input ->
            when {
                status == 429 -> {
                    peer.onRateLimited(retryAfter)
                    throw RpcException.RateLimited(retryAfter)
                }
                status in 400..499 -> {
                    val bytes = input.readBytes()
                    val answers = runCatching { RpcCodec.decode(java.io.ByteArrayInputStream(bytes)) }.getOrNull()
                    val sent = requests.indices.map { first + it }
                    val refused = answers != null && sent.all { (answers[it] as? RpcResult.Err)?.let { e -> rules.refusesQuery(e) } == true }
                    if (refused) answers!! else throw RpcException.Http(status)
                }
                status !in 200..299 -> throw RpcException.Http(status)
                else -> try {
                    RpcCodec.decode(input)
                } catch (e: RpcException) {
                    throw e
                } catch (e: NetFailure) {
                    throw e
                } catch (e: Exception) {
                    throw RpcException.Malformed(e)
                }
            }
        }
        val deadline = clock.monoMs() + timeout
        var remaining = timeout
        while (true) {
            val query = PostRequest(peer.config.httpUrl, body, remaining,
                peer.config.host, peer.config.burst, peer.config.maxBatch, methods)
            val exchange = BatchExchange.start(attempt.dispatch(peer, query))
            val byId = try {
                transport.postJson(exchange, decode)
            } catch (_: HostDispatch.Unsent) {
                remaining = deadline - clock.monoMs()
                if (remaining <= 0) throw RpcException.WindowFull(0)
                continue
            }
            return requests.indices.map { i -> byId[first + i] ?: throw RpcException.Malformed(IllegalStateException("missing id ${first + i}")) }
        }
    }
}
