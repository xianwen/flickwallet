package app.flickwallet.model

object SendReasons {
    const val OFFLINE = "Offline"
    const val LOADING = "Reading balances"
    const val NO_BALANCE = "No balance"
    const val KEY_CHANGED = "Phone security changed"

    const val KEY_OLD_PIN = "Locked by the old PIN"

    const val KEYS_DIFFER = "Addresses don't match this phrase"

    fun helper(reason: String?): String? = if (reason == KEY_CHANGED || reason == KEYS_DIFFER) "$reason." else null

    fun receiveOff(reason: String?): Boolean = reason == KEYS_DIFFER
}
