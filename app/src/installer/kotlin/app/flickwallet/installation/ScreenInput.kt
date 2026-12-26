package app.flickwallet.installation

import app.flickwallet.handlers.PullHandler
import app.flickwallet.input.ManualInput

abstract class ScreenInput {
    protected abstract fun accept(wallet: Long, address: String): Boolean

    private val input = object : ManualInput {
        override fun pull(wallet: Long, address: String) = accept(wallet, address)
    }

    fun bind(wallet: Long, address: String): Action = Action.bind(input, wallet, address)

    class Action private constructor(private val handler: PullHandler) : () -> Unit {
        override fun invoke() { perform() }
        fun perform() = handler.perform()
        fun dispose() = handler.dispose()

        internal companion object {
            fun bind(input: ManualInput, wallet: Long, address: String) = Action(PullHandler(input, wallet, address))
        }
    }
}
