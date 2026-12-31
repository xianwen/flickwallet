package app.flickwallet.core

import app.flickwallet.core.rust.AccountNameChoice as RAccountNameChoice
import app.flickwallet.core.rust.WalletNameCheck as RWalletNameCheck
import app.flickwallet.core.rust.checkWalletName as rCheckWalletName
import app.flickwallet.core.rust.suggestAccountName as rSuggestAccountName
import app.flickwallet.core.rust.walletNamingPreview as rWalletNamingPreview

object WalletNaming {
    sealed interface Check {
        data object Blank : Check

        data class Ok(val name: String) : Check

        data class TooLong(val count: Int) : Check

        data class Taken(val name: String) : Check
    }

    sealed interface AccountName {
        data class Typed(val name: String) : AccountName

        data object Generated : AccountName
    }

    data class Preview(val check: Check, val first: AccountName, val second: AccountName)

    fun check(input: String, taken: Collection<String>): Check = rCheckWalletName(input, taken.toList()).kt()

    fun account(walletName: String?, index: Int, taken: Collection<String>): AccountName {
        require(index >= 0) { "account index must not be negative" }
        return rSuggestAccountName(walletName, index.toUInt(), taken.toList()).kt()
    }

    fun preview(input: String, taken: Collection<String>): Preview =
        rWalletNamingPreview(input, taken.toList()).let { Preview(it.check.kt(), it.first.kt(), it.second.kt()) }

    private fun RWalletNameCheck.kt(): Check = when (this) {
        is RWalletNameCheck.Blank -> Check.Blank
        is RWalletNameCheck.Ok -> Check.Ok(name)
        is RWalletNameCheck.TooLong -> Check.TooLong(count.toInt())
        is RWalletNameCheck.Taken -> Check.Taken(name)
    }

    private fun RAccountNameChoice.kt(): AccountName = when (this) {
        is RAccountNameChoice.Typed -> AccountName.Typed(name)
        is RAccountNameChoice.Generated -> AccountName.Generated
    }
}
