package app.flickwallet.model

import app.flickwallet.R
import app.flickwallet.core.ChainKind
import app.flickwallet.core.Network
import app.flickwallet.core.WatchIdentifier
import app.flickwallet.data.store.WalletGroup
import app.flickwallet.data.store.WatchAdd
import app.flickwallet.data.store.WatchTarget

sealed interface WatchCheck {
    data object Nothing : WatchCheck

    data class Ok(val target: WatchTarget) : WatchCheck

    data class Refused(val line: String, val clear: Boolean = false) : WatchCheck
}

internal object WatchChecks {
    fun parse(network: Network, text: String): WatchCheck {
        if (text.isBlank()) return WatchCheck.Nothing
        return when (val p = WatchIdentifier.parse(network, text)) {
            is WatchIdentifier.Parse.Target -> WatchCheck.Ok(WatchTarget(p.chain, p.kind == WatchIdentifier.Kind.ACCOUNT_KEY, p.value))
            is WatchIdentifier.Parse.Refused -> when (p.reason) {
                WatchIdentifier.Refusal.SECRET -> WatchCheck.Refused(AppText(R.string.watch_secret), clear = true)
                WatchIdentifier.Refusal.WRONG_NETWORK ->
                    WatchCheck.Refused(AppText(if (network == Network.MAINNET) R.string.watch_wrong_network_testnet else R.string.watch_wrong_network_mainnet))
                WatchIdentifier.Refusal.UNSUPPORTED_KEY -> WatchCheck.Refused(unsupported(network, text.trim()))
                WatchIdentifier.Refusal.UNKNOWN -> WatchCheck.Nothing
            }
        }
    }

    private fun unsupported(network: Network, text: String): String {
        val want = accountKeyPrefix(network)
        val prefix = text.take(4).takeIf { it in KNOWN_PREFIXES }
        return if (prefix != null) AppText(R.string.watch_unsupported_key, prefix, want) else AppText(R.string.watch_unsupported_other, want)
    }

    fun accountKeyPrefix(network: Network): String = if (network == Network.MAINNET) "zpub" else "vpub"

    private val KNOWN_PREFIXES = listOf("xpub", "ypub", "zpub", "tpub", "upub", "vpub").let { p -> p + listOf("ypub", "zpub", "upub", "vpub").map { it.replaceFirstChar(Char::uppercaseChar) } }.toSet()

    fun conflictLine(conflict: WatchAdd, groups: List<WalletGroup>): String? {
        fun shown(stored: String) = groups.firstOrNull { it.name == stored }?.let { GeneratedNames.of(it).name } ?: stored
        return when (conflict) {
            is WatchAdd.AlreadyWatched -> AppText(R.string.watch_already_added, shown(conflict.name))
            is WatchAdd.InSigningWallet -> AppText(R.string.watch_in_signing, shown(conflict.name))
            is WatchAdd.Added -> null
        }
    }

    fun addressOnly(target: WatchTarget?): Boolean = target != null && target.chain == ChainKind.BTC && !target.accountKey
}
