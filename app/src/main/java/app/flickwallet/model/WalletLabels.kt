package app.flickwallet.model

import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletGroup

object WalletLabels {
    fun walletOf(account: WalletEntry?, groups: List<WalletGroup>): String? =
        if (groups.size < 2) null else account?.groupId?.let { g -> groups.firstOrNull { it.id == g }?.name }

    fun withWallet(account: WalletEntry, groups: List<WalletGroup>): String =
        listOfNotNull(walletOf(account, groups), account.name).joinToString(", ")
}
