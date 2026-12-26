package app.flickwallet.data.history

import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import app.flickwallet.data.net.HostCaps
import app.flickwallet.data.net.HostLimiter
import app.flickwallet.data.net.hostState
import app.flickwallet.data.rpc.Backoff
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.rpc.sleepAware

import app.flickwallet.data.health.HostState
import app.flickwallet.data.net.ProviderHealth
class HostGate(
    private val clock: Clock = Clock.System,
    caps: HostCaps = HostCaps(),
    private val random: Random = Random.Default,
    private val elapsed: Boolean = false,
) {
    val limiter = HostLimiter("history", caps, clock = if (elapsed) clock.sleepAware() else clock, elapsedHolds = elapsed)

    val health = ProviderHealth(clock)

    fun hostState(host: String): HostState =
        health.hostState(host, HostState.HISTORY, limited = hostWaitLeftMs() > 0 && limiter.holdWhy != HostLimiter.Hold.REFUSED, slowCounts = false)

    val hostWaitWhy: HistoryFailure get() = if (limiter.holdWhy == HostLimiter.Hold.REFUSED) HistoryFailure.Blocked else HistoryFailure.RateLimited

    private fun time() = if (elapsed) clock.elapsedMs() else clock.nowMs()
    private fun wall(at: Long) = if (elapsed) clock.nowMs() + (at - time()) else at

    private class StreamWait(val backoff: Backoff, var why: HistoryFailure) {
        @Volatile var deadline = 0L
        @Volatile var retryAtMs = 0L
        var atMs = 0L
    }

    data class Failure(val why: HistoryFailure, val atMs: Long, val retryAtMs: Long, val inARow: Int)

    private val streams = ConcurrentHashMap<String, StreamWait>()

    @Volatile var retrying: Boolean = true

    val hostWaitUntilMs: Long get() = if (elapsed && hostWaitLeftMs() == 0L) 0L else limiter.holdUntil

    fun hostWaitLeftMs(): Long = limiter.waitLeftMs()

    fun holdUntil(atMs: Long) = limiter.hold(atMs)

    suspend fun pace() = limiter.pace()

    fun failed(key: String, why: HistoryFailure): Long {
        val w = streams.getOrPut(key) { StreamWait(Backoff(BACKOFF_MS, jitter = 0.2, random = random), why) }
        synchronized(w) {
            val now = clock.nowMs()
            val delay = w.backoff.next()
            w.deadline = (if (elapsed) time() else now) + delay
            w.retryAtMs = now + delay
            w.why = why
            w.atMs = now
            return w.retryAtMs
        }
    }

    fun succeeded(key: String) {
        streams.remove(key)
    }

    fun failure(key: String): Failure? = streams[key]?.let { synchronized(it) { Failure(it.why, it.atMs, it.retryAtMs, it.backoff.attempt) } }

    fun retryAtMs(key: String): Long? = streams[key]?.retryAtMs

    fun due(key: String): Boolean {
        val w = streams[key] ?: return true
        return retrying && time() >= w.deadline
    }

    fun forget(prefix: String) {
        streams.keys.removeIf { it.startsWith(prefix) }
    }

    fun nextRetryAtMs(prefix: String = ""): Long? {
        val now = clock.nowMs()
        val streamAt = if (!retrying) null else streams.entries.filter { it.key.startsWith(prefix) }.map { wall(it.value.deadline) }.filter { it > now }.minOrNull()
        val host = if (elapsed) hostWaitLeftMs().takeIf { it > 0 }?.let { now + it } else hostWaitUntilMs.takeIf { it > now }
        return listOfNotNull(streamAt, host).minOrNull()
    }

    companion object {
        val BACKOFF_MS = HostLimiter.STEPS_MS
    }
}
