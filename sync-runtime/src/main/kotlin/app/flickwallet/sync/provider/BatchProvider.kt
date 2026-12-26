package app.flickwallet.sync.provider

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import app.flickwallet.time.Clock

interface BatchPeer : ProviderNode {
    val id: String
    val range: Long
    val primary: Boolean
    val standard: Boolean
    val success: Double
    val identified: Boolean
    val excluded: Boolean
    val held: Boolean
    val full: Boolean
    val until: Long
    val maxGroup: Int
    val hedgeDelay: Long
    val available: Double
    fun debit(n: Int): Boolean
    fun waitFor(n: Int): Long
    fun reserve(methods: List<String>): Long?
}

interface BatchProtocol<P : Any, Q : Any, A : Any> {
    fun node(peer: P): BatchPeer
    fun method(request: Q): String
    fun blocked(until: Long): Throwable
    fun failed(last: Throwable?): Throwable
    fun isLimit(error: Throwable?): Boolean
    fun window(error: Throwable?): Long?
    fun noWindow(wait: Long): Throwable
    fun validate(peer: P, answers: List<A>)
    suspend fun measure(peer: P, body: suspend () -> List<A>): List<A>
    suspend fun exchange(attempt: Attempt<P>, requests: List<Q>, first: Long, timeout: Long): List<A>
}

class BatchProvider<P : Any, Q : Any, A : Any>(
    private val peers: () -> List<P>,
    private val protocol: BatchProtocol<P, Q, A>,
    private val clock: Clock,
    private val identityRequired: Boolean,
    private val probeInterval: Long,
    private val readTimeout: Long,
    private val deliveryTimeout: Long,
) {
    private val ids = AtomicLong(1)
    private fun node(peer: P) = protocol.node(peer)

    fun ranked(): List<P> {
        val usable = peers().filter {
            val n = node(it)
            (!identityRequired || n.identified) && !n.excluded && !n.held && !n.full
        }
        val (closed, open) = usable.partition { !node(it).isolated }
        val (own, rest) = closed.partition { node(it).primary && node(it).success >= 0.5 }
        return own + rest.sortedBy { node(it).cost } + open.filter { node(it).probeDue }
    }

    fun nextTry() = peers().filter { !node(it).excluded }.minOfOrNull { node(it).until } ?: 0L
    fun primary() = ranked().firstOrNull() ?: throw protocol.blocked(nextTry())
    fun configured() = peers().count { !node(it).excluded }

    val archive = ArchiveWalk(::ranked, ::node)

    suspend fun <T : Any> confirm(
        request: Q, observe: (String, Result<A>) -> T?,
    ): T? {
        val peers = ranked()
        val targets = peers.filter { node(it).standard }.ifEmpty { peers }.take(2)
        for (peer in targets) {
            val host = node(peer).origin
            val answer = try {
                Result.success(pinned(peer, listOf(request), 0.0).single())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure(e)
            }
            observe(host, answer)?.let { return it }
        }
        return null
    }

    suspend fun identify(request: Q, accept: (P, A) -> Unit) {
        for (peer in peers().filter { !node(it).identified }) {
            val answer = runCatching { send(peer, listOf(request), 5_000).single() }.getOrNull() ?: continue
            accept(peer, answer)
        }
    }

    suspend fun pinned(peer: P, requests: List<Q>, reserve: Double): List<A> {
        val n = node(peer)
        while (true) {
            if (n.held) throw protocol.blocked(n.until)
            if (n.available - requests.size >= reserve && n.debit(requests.size)) break
            delay(n.waitFor(requests.size + kotlin.math.ceil(reserve).toInt()).coerceIn(50, 5_000))
        }
        return send(peer, requests, readTimeout)
    }

    suspend fun read(requests: List<Q>): Pair<P, List<A>> {
        require(requests.isNotEmpty())
        return hedged(requests.size) { it to send(it, requests, readTimeout) }
    }

    suspend fun deliver(request: () -> Q): List<A?>? = coroutineScope {
        val targets = ranked().asSequence().filter { node(it).debit(1) }.take(2).toList()
        if (targets.isEmpty()) return@coroutineScope null
        val call = request()
        targets.map { peer ->
            async { runCatching { send(peer, listOf(call), deliveryTimeout).single() }.getOrNull() }
        }.awaitAll()
    }

    suspend fun probe(requests: List<Q>) = coroutineScope {
        peers().filter { !node(it).excluded }
            .map { peer -> async { runCatching { send(peer, requests, readTimeout) } } }.awaitAll()
        Unit
    }

    suspend fun quorum(requests: List<Q>): List<List<A>?> = coroutineScope {
        require(requests.isNotEmpty())
        peers().filter { peer ->
            val n = node(peer)
            n.identified && !n.excluded && !n.held && n.debit(requests.size)
        }.map { peer -> async { runCatching { send(peer, requests, readTimeout) }.getOrNull() } }.awaitAll()
    }

    suspend fun <T> round(
        withRange: Boolean, background: Boolean,
        build: suspend (P?) -> T, requests: (T) -> List<Q>,
    ): Triple<P, T, List<A>> {
        if (!withRange && !background) {
            val work = build(null)
            val (peer, answers) = read(requests(work))
            return Triple(peer, work, answers)
        }
        val candidates = ranked().take(2)
        for ((index, peer) in candidates.withIndex()) {
            val work = build(peer)
            try {
                return Triple(peer, work, pinned(peer, requests(work), 0.0))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (index == candidates.lastIndex) throw e
            }
        }
        throw protocol.blocked(nextTry())
    }

    private suspend fun send(peer: P, requests: List<Q>, timeout: Long): List<A> {
        val n = node(peer)
        if (!n.claimProbe()) throw protocol.blocked(clock.monoMs() + probeInterval)
        return protocol.measure(peer) {
            val groups = requests.chunked(n.maxGroup.coerceAtLeast(1))
            val answers = coroutineScope {
                groups.map { group ->
                    async {
                        n.reserve(group.map(protocol::method))?.let { throw protocol.noWindow(it) }
                        val first = ids.getAndAdd(group.size.toLong())
                        admitted(peer) { protocol.exchange(it, group, first, timeout) }
                    }
                }.awaitAll()
            }.flatten()
            protocol.validate(peer, answers)
            answers
        }
    }

    private suspend fun <T> hedged(cost: Int, op: suspend (P) -> T): T = coroutineScope {
        val order = ranked()
        if (order.isEmpty()) throw protocol.blocked(nextTry())
        val results = Channel<Pair<P, Result<T>>>(Channel.UNLIMITED)
        val jobs = ArrayList<Job>()
        var next = 0
        fun launchNext(): P? {
            while (next < order.size) {
                val s = order[next++]
                if (!node(s).debit(cost)) continue
                jobs += launch {
                    val r = try {
                        Result.success(op(s))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Result.failure(e)
                    }
                    results.send(s to r)
                }
                return s
            }
            return null
        }

        var current = launchNext() ?: throw protocol.blocked(clock.monoMs() + order.minOf { node(it).waitFor(cost) })
        var done = 0
        var last: Throwable? = null
        val windowWaits = ArrayList<Long>()
        while (true) {
            val canHedge = next < order.size
            val r = if (canHedge) withTimeoutOrNull(node(current).hedgeDelay) { results.receive() } else results.receive()
            if (r == null) {
                current = launchNext() ?: current
                continue
            }
            done++
            val value = r.second.getOrNull()
            if (value != null || r.second.isSuccess) {
                jobs.forEach { it.cancel() }
                @Suppress("UNCHECKED_CAST")
                return@coroutineScope value as T
            }
            last = r.second.exceptionOrNull()
            protocol.window(last)?.let { windowWaits += it }
            launchNext()?.let {
                current = it
                continue
            }
            if (done == jobs.size) {
                if (protocol.isLimit(last) && ranked().isEmpty()) throw protocol.blocked(nextTry())
                if (windowWaits.size == done) throw protocol.blocked(clock.monoMs() + windowWaits.min())
                throw protocol.failed(last)
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException()
    }
}
