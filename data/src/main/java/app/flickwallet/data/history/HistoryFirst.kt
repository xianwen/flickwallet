package app.flickwallet.data.history

import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.net.NetFailure
import app.flickwallet.data.net.refusal
import app.flickwallet.data.rpc.RpcException

enum class FirstFetch { PENDING, DONE, FAILED }

data class HistoryFirstState(
    val assets: Map<AssetId, FirstFetch>,
    val retryAtMs: Long?,
) {
    val pending: Boolean get() = assets.values.any { it == FirstFetch.PENDING }
    val failed: List<AssetId> get() = assets.filterValues { it == FirstFetch.FAILED }.keys.toList()

    companion object {
        fun allDone(assets: List<AssetId>) = HistoryFirstState(assets.associateWith { FirstFetch.DONE }, null)
    }
}

object HistoryStreams {
    const val TXS = "txs"
    const val INTERNAL = "internal"

    fun assets(net: EthNetwork): List<AssetId> = listOf(AssetId.ETH) + net.tokens

    fun of(net: EthNetwork): List<Pair<String, AssetId>> =
        listOf(TXS to AssetId.ETH, INTERNAL to AssetId.ETH) + net.tokens.map { it.symbol.lowercase() to it }

    fun okKey(stream: String) = "hist_first_ok_$stream"
    fun pagesKey(stream: String) = "hist_first_pages_$stream"
    fun errKey(stream: String) = "hist_first_err_$stream"

    const val EXTRA_PAGES = 2

    fun catchKey(stream: String) = "hist_catch_$stream"

    const val CATCH_START = "start"

    fun catchErrKey(stream: String) = "hist_catch_err_$stream"

    fun state(
        net: EthNetwork,
        complete: Boolean,
        meta: Map<String, String>,
        finished: Set<String>,
        retryAtMs: Long?,
    ): HistoryFirstState {
        val assets = assets(net)
        if (complete) return HistoryFirstState.allDone(assets)
        val streams = of(net)
        val map = assets.associateWith { a ->
            val mine = streams.filter { it.second == a }.map { it.first }
            when {
                mine.all { meta[okKey(it)] != null || it in finished } -> FirstFetch.DONE
                mine.any { meta[errKey(it)] != null && meta[okKey(it)] == null && it !in finished } -> FirstFetch.FAILED
                else -> FirstFetch.PENDING
            }
        }
        return HistoryFirstState(map, retryAtMs)
    }
}

interface HistorySource {
    suspend fun fetchNewest(walletId: Long, stream: String): FirstResult
}

sealed interface FirstResult {
    data object Done : FirstResult

    data object More : FirstResult

    data class Failed(val retryAfterMs: Long?, val failure: HistoryFailure, val sent: Boolean = true) : FirstResult {
        companion object {
            fun from(e: Throwable): Failed = when (e) {
                is RpcException.AllFailed -> e.last?.let { from(it) } ?: Failed(null, HistoryFailure.Timeout)
                is RpcException.RateLimited -> Failed(e.retryAfterMs, HistoryFailure.RateLimited)
                is RpcException.AllBackingOff -> Failed(null, HistoryFailure.RateLimited, sent = false)
                is RpcException.WindowFull -> Failed(null, HistoryFailure.RateLimited, sent = false)
                is RpcException.Timeout -> Failed(null, HistoryFailure.Timeout)
                is RpcException.Network -> Failed(null, HistoryFailure.Offline)
                is RpcException.Http -> Failed(null, http(e.status))
                is NetFailure.RateLimited -> Failed(e.retryAfterMs, HistoryFailure.RateLimited)
                is NetFailure.Timeout -> Failed(null, HistoryFailure.Timeout)
                is NetFailure.Unreachable -> Failed(null, HistoryFailure.Offline)
                is NetFailure.Server -> Failed(null, HistoryFailure.Server(e.status))
                is NetFailure.Refused -> Failed(null, http(e.status))
                else -> Failed(null, HistoryFailure.Unexpected)
            }

            private fun http(status: Int): HistoryFailure = when {
                status == 429 -> HistoryFailure.RateLimited
                refusal(status) -> HistoryFailure.Blocked
                else -> HistoryFailure.Server(status)
            }
        }
    }
}

sealed interface HistoryFailure {
    data object Timeout : HistoryFailure
    data object RateLimited : HistoryFailure
    data class Server(val code: Int) : HistoryFailure
    data object Offline : HistoryFailure
    data object Unexpected : HistoryFailure
    data object Blocked : HistoryFailure

    fun code(): String = when (this) {
        Timeout -> "timeout"
        RateLimited -> "rate"
        is Server -> "server:$code"
        Offline -> "offline"
        Unexpected -> "unexpected"
        Blocked -> "blocked"
    }

    companion object {
        fun decode(code: String): HistoryFailure = when {
            code == "timeout" -> Timeout
            code == "rate" -> RateLimited
            code == "offline" -> Offline
            code == "blocked" -> Blocked
            code.startsWith("server:") -> code.removePrefix("server:").toIntOrNull()?.let { Server(it) } ?: Unexpected
            else -> Unexpected
        }
    }
}
