package app.flickwallet.data.rpc

import app.flickwallet.data.net.hostState

import app.flickwallet.data.model.EndpointConfig
import app.flickwallet.data.net.ProviderHealth

import app.flickwallet.data.health.HostState
import app.flickwallet.data.model.EndpointKind
import app.flickwallet.data.net.HostLimiter
import app.flickwallet.data.net.ResumeGrace
import app.flickwallet.sync.provider.BatchPeer
class EndpointState(
    val config: EndpointConfig,
    private val clock: Clock,
    random: kotlin.random.Random = kotlin.random.Random.Default,
    grace: ResumeGrace = ResumeGrace.shared,
) {
    val bucket = TokenBucket(config.ratePerSecond, config.burst, clock)

    val limiter: HostLimiter? = config.caps?.let { HostLimiter(config.host, it, clock) }

    internal val route = object : BatchPeer {
        override val id get() = config.id
        override val range get() = config.logsRange
        override val origin get() = config.host
        override val primary get() = config.kind == EndpointKind.OWN
        override val standard get() = config.kind == EndpointKind.DEFAULT
        override val success get() = successRate()
        override val cost get() = score()
        override val isolated get() = breakerOpen
        override val probeDue get() = probeDue()
        override val pages get() = config.logsRange > 0
        override val identified get() = chainChecked
        override val excluded get() = wrongChain
        override val held get() = isBackingOff()
        override val full get() = windowFull()
        override val until get() = backoffUntilMs
        override val maxGroup get() = minOf(config.maxBatch, config.burst)
        override val hedgeDelay get() = hedgeAfterMs()
        override val available get() = bucket.available()
        override fun claimProbe() = takeProbe()
        override fun debit(n: Int) = bucket.tryTake(n)
        override fun waitFor(n: Int) = bucket.waitMs(n)
        override fun reserve(methods: List<String>) = limiter?.takeWindow(methods)
    }

    fun windowFull(): Boolean = (limiter?.waitLeftMs() ?: 0L) > 0
    val health = ProviderHealth(clock, grace)
    private val rateBackoff = Backoff.rateLimit(random)
    private val serverBackoff = Backoff.serverError(random)

    var backoffUntilMs = 0L
        private set

    private var rateLimitedUntilMs = 0L
    val latencyMs: Long? get() = health.latencyMs
    val slow: Boolean get() = health.slow
    val headLag: Long get() = health.headLag
    val lastError: String? get() = health.lastError
    val lastErrorAtMs: Long get() = health.lastErrorAtMs
    val lastOkAtMs: Long get() = health.lastOkAtMs
    val lastCallFailed: Boolean get() = health.lastCallFailed
    var wrongChain = false
    @Volatile var chainChecked = false

    val breakerOpen: Boolean get() = health.breakerOpen

    fun probeDue(): Boolean = health.probeDue()

    fun takeProbe(): Boolean = health.takeProbe()

    @Synchronized
    fun isBackingOff(): Boolean = clock.monoMs() < backoffUntilMs

    @Synchronized
    fun rateLimited(): Boolean = clock.monoMs() < rateLimitedUntilMs

    fun hostState(): HostState =
        health.hostState(config.host, limited = rateLimited(), wrongNetwork = wrongChain)

    fun successRate(): Double = health.successRate()

    fun score(): Double = health.score()

    fun hedgeAfterMs(): Long = health.hedgeAfterMs()

    @Synchronized
    fun onSuccess(latencyMs: Long) {
        health.onSuccess(latencyMs)
        rateBackoff.reset()
        serverBackoff.reset()
    }

    @Synchronized
    fun onFailure(e: Throwable) {
        if (e is RpcException.Http && e.status >= 500) backoffUntilMs = maxOf(backoffUntilMs, clock.monoMs() + serverBackoff.next())
        health.onFailure(describe(e), breaker = e !is RpcException.RateLimited)
    }

    @Synchronized
    fun onRateLimited(retryAfterMs: Long?) {
        bucket.drain()
        val delay = retryAfterMs ?: rateBackoff.next()
        rateLimitedUntilMs = maxOf(rateLimitedUntilMs, clock.monoMs() + delay)
        backoffUntilMs = maxOf(backoffUntilMs, rateLimitedUntilMs)
        onFailure(RpcException.RateLimited(retryAfterMs))
    }

    fun noteHeadLag(lag: Long) = health.noteHeadLag(lag)

    @Synchronized
    fun onNetworkBack() {
        health.reset()
        serverBackoff.reset()
        backoffUntilMs = rateLimitedUntilMs.takeIf { it > clock.monoMs() } ?: 0L
    }

    private fun describe(e: Throwable): String = when (e) {
        is RpcException.Http -> "HTTP ${e.status}"
        is RpcException.RateLimited -> "HTTP 429"
        is RpcException.Timeout -> "timeout"
        is RpcException.Network -> "no connection"
        is RpcException.WrongChain -> "wrong network"
        is RpcException.Malformed -> "bad response"
        else -> e.javaClass.simpleName
    }

    companion object {
        const val LAG_LIMIT = ProviderHealth.LAG_LIMIT
        const val BREAKER_FAILURES = ProviderHealth.BREAKER_FAILURES
        const val PROBE_EVERY_MS = ProviderHealth.PROBE_EVERY_MS
    }
}
