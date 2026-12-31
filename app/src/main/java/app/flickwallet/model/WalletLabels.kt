package app.flickwallet.model

import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletGroup

object WalletLabels {
    fun walletOf(account: WalletEntry?, groups: List<WalletGroup>): String? =
        if (groups.size < 2) null else account?.groupId?.let { g -> groups.firstOrNull { it.id == g }?.name }

    fun withWallet(account: WalletEntry, groups: List<WalletGroup>): String =
        listOfNotNull(walletOf(account, groups), account.name).joinToString(", ")

    fun homeName(account: WalletEntry, all: List<WalletEntry>, groups: List<WalletGroup>): String {
        val group = account.groupId?.let { g -> groups.firstOrNull { it.id == g } } ?: return account.name
        val enabled = all.count { it.groupId == group.id && it.address != null && !it.hidden }
        return if (enabled <= 1 && ownName(account, group.name)) group.name else account.name
    }

    fun ownName(account: WalletEntry, walletName: String): Boolean {
        if (account.nameN != null) return true
        val rest = account.name.removePrefix("$walletName ").takeIf { it.length < account.name.length } ?: return false
        return rest.isNotEmpty() && rest.length <= 9 && rest.all { it in '0'..'9' } && !rest.startsWith("0")
    }
}
