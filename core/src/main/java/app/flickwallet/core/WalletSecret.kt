package app.flickwallet.core

import app.flickwallet.core.rust.Wallet

class WalletSecret internal constructor(private var handle: Wallet?) : AutoCloseable {

    val wordCount: Int = live().wordCount().toInt()

    val isClosed: Boolean get() = handle == null

    fun copyForStorage(): ByteArray = live().entropyForStorage()

    internal fun live(): Wallet = checkNotNull(handle) { "WalletSecret is closed" }

    fun share(): WalletSecret = WalletSecret(FlickCore.rust { live().share() })

    override fun close() {
        handle?.close()
        handle = null
    }

    override fun toString(): String = "WalletSecret($wordCount words)"

    companion object {
        fun fromStorage(entropy: ByteArray): WalletSecret {
            try {
                return WalletSecret(FlickCore.rust { Wallet.fromEntropy(entropy) })
            } finally {
                entropy.fill(0)
            }
        }
    }
}
