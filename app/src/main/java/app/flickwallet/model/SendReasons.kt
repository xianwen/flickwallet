package app.flickwallet.model

import androidx.annotation.StringRes
import app.flickwallet.R

enum class SendReason(@StringRes private val words: Int) {
    LOADING(R.string.send_reason_loading),
    NO_BALANCE(R.string.send_reason_no_balance),
    KEY_CHANGED(R.string.send_reason_key_changed),

    KEY_OLD_PIN(R.string.send_reason_key_old_pin),

    KEYS_DIFFER(R.string.send_reason_keys_differ);

    val text: String get() = AppText(words)

    val key: Boolean get() = this == KEY_CHANGED || this == KEY_OLD_PIN || this == KEYS_DIFFER
}

data class SendOff(val reason: SendReason?, private val words: String? = null) {
    init { require((reason == null) != (words == null)) { "a reason or a chip's words, not both" } }

    val text: String get() = reason?.text ?: words!!
}

object SendReasons {
    fun helper(reason: SendReason?): String? =
        if (reason == SendReason.KEY_CHANGED || reason == SendReason.KEYS_DIFFER) line(reason) else null

    fun line(reason: SendReason): String = reason.text + "."

    fun receiveOff(reason: SendReason?): Boolean = reason == SendReason.KEYS_DIFFER
}
