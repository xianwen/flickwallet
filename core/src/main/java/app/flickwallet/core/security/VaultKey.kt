package app.flickwallet.core.security

import app.flickwallet.core.FlickCore
import app.flickwallet.core.rust.MasterKey

class VaultKey internal constructor(private var handle: MasterKey?) : AutoCloseable {
    val id: ByteArray get() = live().id()

    val idHex: String get() = id.toHex()

    val isClosed: Boolean get() = handle == null

    internal fun live(): MasterKey = checkNotNull(handle) { "VaultKey is closed" }

    internal fun bytesForWrap(): ByteArray = live().bytesForWrap()

    override fun close() {
        handle?.close()
        handle = null
    }

    override fun toString() = "VaultKey"

    companion object {
        fun generate(): VaultKey = VaultKey(FlickCore.rust { MasterKey.generate() })

        internal fun fromWrapBytes(bytes: ByteArray): VaultKey =
            try {
                VaultKey(FlickCore.rust { MasterKey.fromWrap(bytes) })
            } finally {
                bytes.fill(0)
            }
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
