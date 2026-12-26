package app.flickwallet.sync.provider

import java.util.IdentityHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

import app.flickwallet.sync.history.Extent
import app.flickwallet.sync.history.HistoryWindow
import app.flickwallet.time.Clock
interface ProviderNode {
    val isolated: Boolean
    val probeDue: Boolean
    val cost: Double
    val pages: Boolean
    val origin: String
    fun claimProbe(): Boolean
}

enum class RouteUse { READ, PAGES }
enum class FailureKind { HOLD, RETRY, PROPAGATE }

class Attempt<P : Any> private constructor(val peer: P, private val control: ProviderNode) {
    private var live = true
    private var pending: Dispatch<*>? = null

    class Dispatch<Q : Any> private constructor(private val attempt: Attempt<*>, private val request: Q) {
        @JvmSynthetic internal fun requireLive() = synchronized(attempt) { check(attempt.live) }

        @JvmSynthetic internal fun take(): Q = synchronized(attempt) {
            check(attempt.live && attempt.pending === this)
            attempt.pending = null
            if (!attempt.control.claimProbe()) throw ProbeUnavailable()
            request
        }

        internal companion object {
            @JvmSynthetic internal fun <Q : Any> issue(attempt: Attempt<*>, request: Q) = Dispatch(attempt, request)
        }
    }

    class ProbeUnavailable internal constructor() : Exception()

    @Synchronized fun <Q : Any> dispatch(peer: P, request: Q): Dispatch<Q> {
        check(live && this.peer === peer && pending == null)
        return Dispatch.issue(this, request).also { pending = it }
    }

    @Synchronized private fun close() {
        live = false
        pending = null
    }

    internal companion object {
        @JvmSynthetic internal suspend fun <P : Any, T> run(peer: P, control: ProviderNode, read: suspend (Attempt<P>) -> T): T {
            val attempt = Attempt(peer, control)
            return try { read(attempt) } finally { attempt.close() }
        }
    }
}

class ProviderSession<P : Any, D : Any, B : Any> private constructor(
    bindings: List<Pair<P, ProviderNode>>, private val bounds: HeightWindow,
) {
    private val peers = bindings.map { it.first }
    private val controls = IdentityHashMap<P, ProviderNode>()
    init {
        require(peers.isNotEmpty())
        for ((peer, control) in bindings) require(controls.put(peer, control) == null)
    }

    private fun control(peer: P) = requireNotNull(controls[peer])

    private class Binding<D>(val store: D, val keyed: Boolean)
    @Volatile private var binding: Binding<D>? = null
    private var initializing: CompletableDeferred<Unit>? = null
    @Volatile private var initialized = false
    val store get() = binding?.store

    @Synchronized fun bind(store: D, keyed: Boolean) {
        val previous = binding
        check((!initialized && previous == null) || previous?.store === store)
        binding = Binding(store, keyed)
    }

    suspend fun initialize(load: suspend (D, Boolean) -> Pair<Long, Long>?) {
        if (initialized) return
        val mine = CompletableDeferred<Unit>()
        val (current, wait) = synchronized(this) {
            if (initialized) return
            val current = binding ?: run { initialized = true; return }
            current to (initializing ?: mine.also { initializing = it })
        }
        if (wait !== mine) {
            wait.await()
            return initialize(load)
        }
        try {
            val seed = load(current.store, current.keyed)
            if (seed != null) bounds.seed(seed.first, seed.second)
            initialized = true
        } finally {
            synchronized(this) { initializing = null }
            mine.complete(Unit)
        }
    }

    private val tips = IdentityHashMap<P, B?>()
    private val requests = IdentityHashMap<P, Long>()
    private val settled = IdentityHashMap<P, Long>()

    fun candidates(use: RouteUse = RouteUse.READ): List<P> {
        val order = peers.sortedWith(compareBy<P> { control(it).isolated }
            .thenBy { control(it).pages }.thenBy { control(it).cost })
        val eligible = if (use == RouteUse.PAGES) order.filter { control(it).pages } else order
        return synchronized(bounds) {
            val (stalled, rest) = eligible.partition { it in tips && tips[it] == null }
            rest + stalled
        }
    }

    fun ranked() = candidates().filter { !control(it).isolated || control(it).probeDue }
    fun inUse() = candidates().firstOrNull { !control(it).isolated }
    fun others(source: P) = candidates().filter { it !== source }
    fun hasPages() = peers.any { control(it).pages }

    suspend fun <T> at(peer: P, read: suspend (Attempt<P>) -> T): T {
        return Attempt.run(peer, control(peer), read)
    }

    suspend fun <T> first(
        use: RouteUse, classify: (Exception) -> FailureKind, unavailable: () -> Exception, read: suspend (Attempt<P>) -> T,
    ): Pair<P, T> {
        var failure: Exception? = null
        var held = false
        for (peer in candidates(use)) {
            if (control(peer).isolated && !control(peer).probeDue) continue
            try {
                return peer to at(peer, read)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val kind = classify(e)
                if (kind == FailureKind.PROPAGATE) throw e
                if (failure == null || held) {
                    failure = e
                    held = kind == FailureKind.HOLD
                }
            }
        }
        throw failure ?: unavailable()
    }

    suspend fun witness(source: P, matches: suspend (Attempt<P>) -> Boolean): Boolean {
        for (peer in others(source)) {
            if (control(peer).origin == control(source).origin || (control(peer).isolated && !control(peer).probeDue)) continue
            if (at(peer, matches)) return true
        }
        return false
    }

    class Request<P : Any, B : Any> private constructor(
        private val owner: ProviderSession<P, *, B>, val source: P, private val sequence: Long?,
    ) {
        private var used = false

        val latest get() = sequence != null

        @JvmSynthetic internal fun admit(): Boolean {
            check(!used)
            used = true
            val current = sequence == null || sequence >= (owner.settled[source] ?: 0)
            if (current && sequence != null) owner.settled[source] = sequence
            return current
        }

        @JvmSynthetic internal fun belongsTo(session: ProviderSession<P, *, B>) = owner === session

        internal companion object {
            @JvmSynthetic internal fun <P : Any, B : Any> issue(owner: ProviderSession<P, *, B>, peer: P, latest: Boolean) =
                synchronized(owner.bounds) {
                    require(owner.peers.any { it === peer })
                    val sequence = if (latest) ((owner.requests[peer] ?: 0) + 1).also { owner.requests[peer] = it } else null
                    Request(owner, peer, sequence)
                }
        }
    }

    class Observation<P : Any, B : Any> private constructor(
        private val owner: ProviderSession<P, *, B>, val source: P, val latest: Boolean, val answer: B,
        val wallMs: Long, val elapsedMs: Long, val generation: Long, val deadline: Long,
    ) {
        internal fun permits(height: Long) = height <= (owner.bounds.limit() ?: Long.MAX_VALUE)
        fun expired() = owner.bounds.clock.elapsedMs() > deadline
        fun current() = owner.bounds.generation == generation
        @JvmSynthetic internal fun tracks(window: HeightWindow) = owner.bounds === window
        fun belongsTo(session: ProviderSession<P, *, B>) = owner === session

        internal companion object {
            @JvmSynthetic internal fun <P : Any, B : Any> resolve(
                owner: ProviderSession<P, *, B>, request: Request<P, B>, answer: B,
                validate: (current: Boolean, wallMs: Long) -> Long,
            ): Observation<P, B> = synchronized(owner.bounds) {
                check(request.belongsTo(owner))
                val current = request.admit()
                val elapsed = owner.bounds.clock.elapsedMs()
                val now = owner.bounds.clock.nowMs()
                val remaining = validate(current, now)
                if (current && request.latest) owner.tips[request.source] = answer
                Observation(owner, request.source, request.latest, answer, now, elapsed, owner.bounds.generation, elapsed + remaining)
            }
        }
    }

    class Expiry<P : Any, B : Any, T : Any> private constructor(
        private val owner: ProviderSession<P, *, B>, private val target: T, private val id: String,
        private val highest: Long,
    ) {
        private var used = false
        fun permits(session: ProviderSession<P, *, B>, transaction: String) =
            session === owner && transaction == id && highest <= (owner.bounds.limit() ?: Long.MAX_VALUE)

        @Synchronized fun consume(session: ProviderSession<P, *, B>, repo: T, transaction: String): Boolean {
            if (target !== repo || used || !permits(session, transaction)) return false
            used = true
            return true
        }

        internal companion object {
            @JvmSynthetic internal fun <P : Any, B : Any, T : Any> issue(
                owner: ProviderSession<P, *, B>, target: T, id: String, views: List<Observation<P, B>>,
                required: Int, height: (B) -> Long,
            ): Expiry<P, B, T> {
                require(required > 0)
                val distinct = IdentityHashMap<P, Unit>()
                for (view in views) {
                    require(view.belongsTo(owner) && !view.latest)
                    distinct[view.source] = Unit
                }
                require(distinct.size >= minOf(required, owner.peers.size))
                return Expiry(owner, target, id, views.maxOf { height(it.answer) })
            }
        }
    }

    fun <T : Any> expiry(target: T, id: String, views: List<Observation<P, B>>, required: Int, height: (B) -> Long) =
        Expiry.issue(this, target, id, views, required, height)

    class Signing<I : Any> private constructor(
        private val input: I, private val review: Review<*, *>, private val height: Long,
        private val duration: Long, private val margin: Long,
    ) {
        private var spent = false

        @Synchronized fun consume(): I? {
            check(!spent)
            spent = true
            return input.takeIf { review.live(height, duration, margin) }
        }

        internal companion object {
            @JvmSynthetic internal fun <I : Any> issue(input: I, review: Review<*, *>, height: Long, duration: Long, margin: Long) =
                Signing(input, review, height, duration, margin)
        }
    }

    class Review<P : Any, B : Any> private constructor(
        private val observation: Observation<P, B>, private val clock: Clock,
        val wallMs: Long, private val elapsedMs: Long,
    ) {
        fun validAt(stamp: Observation<P, B>, now: Long, duration: Long, margin: Long): Boolean =
            stamp === observation && now < wallMs + duration - margin && clock.elapsedMs() - elapsedMs < duration - margin

        internal fun live(height: Long, duration: Long, margin: Long) =
            observation.permits(height) && validAt(observation, clock.nowMs(), duration, margin)

        fun <I : Any> authorize(stamp: Observation<P, B>, input: I, height: Long, duration: Long, margin: Long): Signing<I> {
            require(stamp === observation && height >= 0 && margin in 0 until duration)
            return Signing.issue(input, this, height, duration, margin)
        }

        fun remaining(duration: Long) = minOf(wallMs + duration - clock.nowMs(), duration - (clock.elapsedMs() - elapsedMs))

        internal companion object {
            @JvmSynthetic internal fun <P : Any, B : Any> issue(owner: ProviderSession<P, *, B>, stamp: Observation<P, B>): Review<P, B> {
                check(stamp.latest && stamp.belongsTo(owner))
                val clock = owner.bounds.clock
                return Review(stamp, clock, clock.nowMs(), clock.elapsedMs())
            }
        }
    }

    fun window(stamp: Observation<P, B>, extent: Extent, parts: Int):
        HistoryWindow<D> {
        check(stamp.belongsTo(this) && extent.anchor.equals(stamp.answer))
        return HistoryWindow.issue(checkNotNull(store), stamp, extent, parts)
    }

    fun review(stamp: Observation<P, B>) = Review.issue(this, stamp)

    fun resolve(request: Request<P, B>, answer: B, validate: (current: Boolean, wallMs: Long) -> Long) =
        Observation.resolve(this, request, answer, validate)

    fun start(peer: P, latest: Boolean) = Request.issue(this, peer, latest)

    fun demote(peer: P, answer: B?): Boolean = synchronized(bounds) {
        if (answer != null && tips[peer] !== answer) return false
        tips[peer] = null
        true
    }

    internal companion object {
        @JvmSynthetic internal fun <P : Any, D : Any, B : Any> create(peers: List<Pair<P, ProviderNode>>, bounds: HeightWindow) =
            ProviderSession<P, D, B>(peers, bounds)
    }
}

object DispatchReceiver {
    fun requireLive(grant: Attempt.Dispatch<*>) = grant.requireLive()
    fun <Q : Any> take(grant: Attempt.Dispatch<Q>) = grant.take()
}
