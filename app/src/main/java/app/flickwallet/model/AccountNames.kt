package app.flickwallet.model

import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletGroup
import app.flickwallet.data.store.WalletRules

object AccountNames {
    fun pick(account: String, custom: Boolean, wallet: String?, enabledInWallet: Int): String =
        if (wallet != null && showsWallet(custom, enabledInWallet)) wallet else account

    fun showsWallet(custom: Boolean, enabledInWallet: Int): Boolean = !custom && enabledInWallet < 2

    fun enabled(e: WalletEntry): Boolean = e.address != null && !e.hidden

    fun of(account: WalletEntry, all: List<WalletEntry>, groups: List<WalletGroup>): String = Names(all, groups).of(account)

    class Names(private val all: List<WalletEntry>, groups: List<WalletGroup>) {
        private val byId = all.associateBy { it.id }
        private val walletOf = groups.associateBy { it.id }
        private val enabledIn: Map<Long?, Int> = all.filter(::enabled).groupingBy { it.groupId }.eachCount()

        fun of(e: WalletEntry): String = walletShownFor(e)?.let { GeneratedNames.of(it).name } ?: GeneratedNames.of(e).name

        fun walletShownFor(e: WalletEntry): WalletGroup? {
            val wallet = e.groupId?.let(walletOf::get) ?: return null
            return wallet.takeIf { showsWallet(e.customName, enabledIn[e.groupId] ?: 0) }
        }

        fun of(id: Long): String? = byId[id]?.let(::of)

        fun at(address: String?, btcOwners: Map<String, Long>? = null): String? =
            WalletRules.ownWalletAt(address, all, btcOwners)?.let(::of)
    }

}
