package app.flickwallet.model

import app.flickwallet.core.ChainKind
import app.flickwallet.data.health.ChainHealth

data class ChainFacts(
    val health: ChainHealth<ChainKind>,
    val lastGoodMs: Long? = null,
    val refreshing: Boolean = false,
    val readFailed: Boolean = false,
    val history: HistoryRead = HistoryRead.LOADING,
)

enum class HistoryRead { READ, LOADING, FAILED, PARTIAL }

enum class Net { OK, UNKNOWN, FAILED }

data class ChainVerdict(
    val chain: ChainKind,
    val net: Net,
    val canSend: Boolean,
    val lastGoodMs: Long?,
    val refreshing: Boolean,
    val readFailed: Boolean = false,
    val history: HistoryRead = HistoryRead.LOADING,
)

data class WalletVerdict(val walletId: Long, val online: Boolean, val chains: List<ChainVerdict>) {
    fun of(chain: ChainKind): ChainVerdict? = chains.firstOrNull { it.chain == chain }

    val offline: Boolean get() = !online || (chains.isNotEmpty() && chains.all { it.net == Net.FAILED })
}

object StatusReducer {
    fun verdict(f: ChainFacts, online: Boolean): ChainVerdict {
        val h = f.health
        val net = when {
            h.offline -> Net.FAILED
            h.answered -> Net.OK
            else -> Net.UNKNOWN
        }
        return ChainVerdict(
            h.chain, net,
            canSend = online && !h.offline,
            lastGoodMs = f.lastGoodMs,
            refreshing = f.refreshing,
            readFailed = f.readFailed,
            history = when {
                f.history == HistoryRead.LOADING && (net == Net.FAILED || !online) -> HistoryRead.FAILED
                f.history == HistoryRead.FAILED && f.refreshing -> HistoryRead.LOADING
                else -> f.history
            },
        )
    }
}
