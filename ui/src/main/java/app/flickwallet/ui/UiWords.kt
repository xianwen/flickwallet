package app.flickwallet.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf

@Immutable
data class UiWords(
    val on: String = "On",
    val off: String = "Off",
    val disabled: String = "Disabled",
    val disabledBecause: String = "Disabled. %1\$s",
    val unavailableBecause: String = "unavailable, %1\$s",
    val close: String = "Close",
    val back: String = "Back",
    val cancel: String = "Cancel",
    val dragHandle: String = "Drag handle",
    val expand: String = "Expand",
    val collapse: String = "Collapse",
    val addressEnding: String = "%1\$s ending %2\$s",
    val lessThanCent: String = "less than 1 cent",
    val lessThan: String = "less than",
    val yourWallet: String = "Your wallet, %1\$s",
    val whoYourWallet: String = "%1\$s, your wallet, %2\$s",
) {
    fun disabled(reason: String?): String = if (reason == null) disabled else fill(disabledBecause, reason)
    fun unavailable(reason: String): String = fill(unavailableBecause, reason)
    fun yourWallet(name: String): String = fill(yourWallet, name)
    fun whoYourWallet(who: String, name: String): String = fill(whoYourWallet, who, name)
    fun addressEnding(start: String, end: String): String = fill(addressEnding, start, end)

    companion object {
        private val SLOT = Regex("%([1-9])\\\$s")

        fun fill(pattern: String, vararg args: String): String =
            SLOT.replace(pattern) { m -> args.getOrNull(m.groupValues[1].toInt() - 1) ?: m.value }
    }
}

val LocalUiWords = staticCompositionLocalOf { UiWords() }
