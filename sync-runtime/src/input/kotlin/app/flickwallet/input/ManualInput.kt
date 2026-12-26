package app.flickwallet.input

interface ManualInput {
    fun pull(wallet: Long, address: String): Boolean
}
