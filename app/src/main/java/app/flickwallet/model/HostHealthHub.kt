package app.flickwallet.model

import app.flickwallet.core.ChainKind
import app.flickwallet.data.health.ChainHealth
import app.flickwallet.data.rpc.Clock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal class HostHealthHub(
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val kinds: () -> List<ChainKind>,
    private val group: (ChainKind) -> ServerList.ChainGroup,
    private val probe: suspend (ChainKind) -> Unit,
    private val foreground: StateFlow<Boolean>,
    private val online: StateFlow<Boolean>,
) {
    companion object {
        const val SAMPLE_MS = 1_000L
        const val PROBE_MS = 30_000L
    }

    private val _groups = MutableStateFlow<Map<ChainKind, ServerList.ChainGroup>>(emptyMap())
    private val _health = MutableStateFlow<Map<ChainKind, ChainHealth<ChainKind>>>(emptyMap())

    val groups: StateFlow<Map<ChainKind, ServerList.ChainGroup>> get() = _groups.also { start() }

    val health: StateFlow<Map<ChainKind, ChainHealth<ChainKind>>> get() = _health.also { start() }

    private val started = AtomicBoolean(false)
    private val watchers = AtomicInteger(0)

    private val watchBegan = AtomicBoolean(false)

    private var nextProbeMs = 0L

    fun sample() {
        if (started.get()) read()
    }

    suspend fun watch(): Nothing {
        start()
        watchers.incrementAndGet()
        watchBegan.set(true)
        try {
            awaitCancellation()
        } finally {
            watchers.decrementAndGet()
        }
    }

    private fun start() {
        if (!started.compareAndSet(false, true)) return
        nextProbeMs = clock.elapsedMs() + PROBE_MS
        scope.launch {
            foreground.collectLatest { fg ->
                if (fg) coroutineScope {
                    while (true) {
                        tick(this)
                        delay(SAMPLE_MS)
                    }
                }
            }
        }
    }

    @Synchronized
    private fun read() {
        val g = kinds().associateWith(group)
        _health.value = g.mapValues { (_, c) -> ServerList.health(c) }
        _groups.value = g
    }

    private var round: Job? = null

    private fun tick(loop: CoroutineScope) {
        read()
        val now = clock.elapsedMs()
        if (watchBegan.getAndSet(false)) nextProbeMs = now
        if (!online.value) return
        val targets = if (watchers.get() > 0) _groups.value.keys.toList()
        else _health.value.filterValues { it.offline }.keys.toList()
        if (targets.isEmpty()) {
            nextProbeMs = now + PROBE_MS
            return
        }
        if (now < nextProbeMs) return
        nextProbeMs = now + PROBE_MS
        if (round?.isActive == true) return
        round = loop.launch {
            for (k in targets) {
                launch {
                    try {
                        probe(k)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                    sample()
                }
            }
        }
    }
}
