package app.flickwallet.handlers

import app.flickwallet.input.ManualInput

class PullHandler(private val input: ManualInput, private val wallet: Long, private val address: String) {
    private var live = true

    @Synchronized fun perform(): Boolean = live && input.pull(wallet, address)
    @Synchronized fun dispose() { live = false }
}
