package app.flickwallet.ui

sealed class ButtonAction private constructor() {
    class Ready(val run: () -> Unit) : ButtonAction()
    class Disabled(val reason: String?, val explain: (() -> Unit)? = null) : ButtonAction()

    val enabled: Boolean get() = this is Ready
    val click: () -> Unit get() = (this as? Ready)?.run ?: NoAction

    companion object {
        fun of(enabled: Boolean, run: () -> Unit, reason: String? = null, explain: (() -> Unit)? = null): ButtonAction =
            if (enabled) Ready(run) else Disabled(reason, explain)
    }
}
