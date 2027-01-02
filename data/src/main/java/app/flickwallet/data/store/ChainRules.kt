package app.flickwallet.data.store

import app.flickwallet.core.ChainKind
import app.flickwallet.data.model.AssetId

internal object ChainRules {
    enum class Notice {
        BLOCK,

        SEEN,
    }

    fun notice(c: ChainKind): Notice = when (c) {
        ChainKind.ETH, ChainKind.BNB -> Notice.BLOCK
        ChainKind.SOLANA, ChainKind.TRON -> Notice.BLOCK
        ChainKind.BTC -> Notice.SEEN
    }

    fun foldsCase(c: ChainKind): Boolean = when (c) {
        ChainKind.BNB, ChainKind.ETH -> true
        ChainKind.BTC -> true
        ChainKind.SOLANA, ChainKind.TRON -> false
    }

    fun norm(c: ChainKind, address: String): String = if (foldsCase(c)) address.lowercase() else address

    fun account(c: ChainKind): Regex = when (c) {
        ChainKind.ETH, ChainKind.BNB -> ETH_ACCOUNT
        ChainKind.BTC -> BTC_ACCOUNT
        ChainKind.SOLANA -> Regex("^[1-9A-HJ-NP-Za-km-z]{32,44}$")
        ChainKind.TRON -> TRON_ACCOUNT
    }

    private val ETH_ACCOUNT = Regex("^0x[0-9a-fA-F]{40}$")
    private val BTC_ACCOUNT = Regex("^(bc|tb)1[02-9ac-hj-np-z]{8,87}$")
    private val TRON_ACCOUNT = Regex("^T[1-9A-HJ-NP-Za-km-z]{33}$")

    fun isAccount(address: String): Boolean = address.isEmpty() || ChainKind.entries.any { account(it).matches(address) }

    fun minusOneIsOwnSend(c: ChainKind): Boolean = when (c) {
        ChainKind.ETH -> true
        ChainKind.BTC -> true
        ChainKind.SOLANA, ChainKind.TRON, ChainKind.BNB -> false
    }

    fun assetsSql(pick: (ChainKind) -> Boolean): String =
        AssetId.entries.filter { pick(it.chain) }.ifEmpty { return "('')" }.joinToString(",", "(", ")") { "'${it.name}'" }
}
