package app.flickwallet.data.history

import app.flickwallet.core.ChainKind
import app.flickwallet.core.Network
import app.flickwallet.data.store.WalletRepository

object HistorySkips {
    const val PREFIX = "hist_skip_"

    const val MAX_PER_CHAIN = 200

    const val RETRY_EVERY_MS = 24 * 60 * 60_000L

    private const val MAX_CONTEXT = 200

    object Reason {
        const val UNSUPPORTED = "unsupported"
        const val UNREADABLE = "unreadable"
    }

    data class Skip(val id: String, val reason: String, val firstMs: Long, val lastTriedMs: Long, val context: String)

    fun prefix(chain: ChainKind, network: Network) = PREFIX + chain.name.lowercase() + "_" + network.name.lowercase() + "_"

    fun key(chain: ChainKind, network: Network, id: String) = prefix(chain, network) + id

    private fun decode(id: String, value: String): Skip? {
        val parts = value.split('|', limit = 4)
        if (parts.size < 3) return null
        return Skip(id, parts[0], parts[1].toLongOrNull() ?: return null, parts[2].toLongOrNull() ?: return null, parts.getOrElse(3) { "" })
    }

    suspend fun record(
        repo: WalletRepository, chain: ChainKind, network: Network, id: String, reason: String, nowMs: Long, context: String = "",
    ): Boolean {
        require(id.isNotEmpty() && '|' !in reason)
        val key = key(chain, network, id)
        val old = repo.meta(key)?.let { decode(id, it) }
        if (old == null && repo.metaPrefixed(prefix(chain, network)).size >= MAX_PER_CHAIN) return false
        val safe = context.replace('|', '/').take(MAX_CONTEXT)
        repo.putMeta(key, "$reason|${old?.firstMs ?: nowMs}|$nowMs|$safe")
        return true
    }

    suspend fun all(repo: WalletRepository, chain: ChainKind, network: Network): List<Skip> {
        val prefix = prefix(chain, network)
        return repo.metaPrefixed(prefix).mapNotNull { (k, v) -> decode(k.removePrefix(prefix), v) }
    }

    suspend fun due(repo: WalletRepository, chain: ChainKind, network: Network, nowMs: Long, processStartMs: Long, limit: Int): List<Skip> =
        all(repo, chain, network).filter { it.lastTriedMs < processStartMs || nowMs - it.lastTriedMs >= RETRY_EVERY_MS }
            .sortedBy { it.lastTriedMs }.take(limit)

    suspend fun clear(repo: WalletRepository, chain: ChainKind, network: Network, id: String) = repo.deleteMeta(key(chain, network, id))
}
