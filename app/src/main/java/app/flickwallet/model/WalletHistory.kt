package app.flickwallet.model

import app.flickwallet.data.history.HistoryFailure
import app.flickwallet.data.history.HistorySync
import app.flickwallet.data.history.HostGate

import app.flickwallet.core.ChainKind
sealed interface Fetch {
    data object Idle : Fetch

    data object Running : Fetch

    data class Waiting(val untilMs: Long, val why: HistoryFailure) : Fetch

    data class Failed(val why: HistoryFailure, val atMs: Long) : Fetch
}

val Fetch.failure: HistoryFailure?
    get() = when (this) {
        is Fetch.Waiting -> why
        is Fetch.Failed -> why
        else -> null
    }

data class WalletHistory(
    val first: Fetch,
    val refresh: Fetch = Fetch.Idle,
    val caughtAtMs: Long? = null,
    val paged: Map<ChainKind, Fetch> = emptyMap(),
) {
    companion object {
        fun readOf(h: WalletHistory?): HistoryRead = when (val f = h?.first) {
            null, Fetch.Running -> HistoryRead.LOADING
            Fetch.Idle -> HistoryRead.READ
            is Fetch.Waiting -> if (f.why == HistoryFailure.RateLimited) HistoryRead.LOADING else HistoryRead.FAILED
            is Fetch.Failed -> HistoryRead.FAILED
        }

        val UNREAD = WalletHistory(first = Fetch.Running)

        fun withPaged(cur: WalletHistory?, paged: Map<ChainKind, Fetch>): WalletHistory =
            (cur ?: UNREAD).copy(paged = paged)

        fun refreshOf(
            owed: Boolean,
            streams: List<String>,
            errors: Map<String, HistorySync.CatchError>,
            hostWaitUntilMs: Long,
            retryAtMs: Long?,
            retrying: Boolean,
            nowMs: Long,
            hostWaitWhy: HistoryFailure = HistoryFailure.RateLimited,
        ): Fetch {
            if (streams.isEmpty()) return if (owed) Fetch.Running else Fetch.Idle
            if (streams.any { it !in errors }) {
                return if (hostWaitUntilMs > nowMs) Fetch.Waiting(hostWaitUntilMs, hostWaitWhy) else Fetch.Running
            }
            val why = errors.getValue(streams.first()).why
            if (!retrying) return Fetch.Failed(why, errors.values.maxOf { it.atMs })
            return Fetch.Waiting(maxOf(hostWaitUntilMs, retryAtMs ?: nowMs), why)
        }

        fun firstOf(
            pending: List<String>,
            failures: Map<String, HostGate.Failure>,
            inFlight: Boolean,
            hostWaitUntilMs: Long,
            retrying: Boolean,
            nowMs: Long,
            hostWaitWhy: HistoryFailure = HistoryFailure.RateLimited,
        ): Fetch {
            if (pending.isEmpty()) return Fetch.Idle
            if (pending.all { it in failures }) {
                val f = failures.getValue(pending.first())
                if (!retrying) return Fetch.Failed(f.why, failures.values.maxOf { it.atMs })
                return Fetch.Waiting(maxOf(hostWaitUntilMs, failures.values.minOf { it.retryAtMs }), f.why)
            }
            if (inFlight) return Fetch.Running
            return if (hostWaitUntilMs > nowMs) Fetch.Waiting(hostWaitUntilMs, hostWaitWhy) else Fetch.Running
        }
    }
}
