package app.flickwallet.data.rpc

internal fun Clock.sleepAware(): Clock = object : Clock by this {
    override fun monoMs() = this@sleepAware.elapsedMs()
}
