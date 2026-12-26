package app.flickwallet.model

import app.flickwallet.core.WalletSecret

internal class PendingSecret {
    private class Held(val secret: WalletSecret) {
        var users = 0
        var discarded = false
    }

    private val lock = Any()
    private var held: Held? = null
    private var heldWords: List<String> = emptyList()

    val holds: Boolean get() = synchronized(lock) { held != null }

    val words: List<String> get() = synchronized(lock) { heldWords }

    fun set(secret: WalletSecret, words: List<String> = emptyList()) {
        val close = synchronized(lock) {
            val old = retire()
            held = Held(secret)
            heldWords = words
            old
        }
        close?.close()
    }

    fun discard() {
        synchronized(lock) { retire() }?.close()
    }

    suspend fun <T> use(block: suspend (secret: WalletSecret, discarded: () -> Boolean) -> T): T? {
        val h = synchronized(lock) { held?.also { it.users++ } } ?: return null
        try {
            return block(h.secret) { synchronized(lock) { h.discarded } }
        } finally {
            val last = synchronized(lock) {
                h.users--
                h.discarded && h.users == 0
            }
            if (last) h.secret.close()
        }
    }

    private fun retire(): WalletSecret? {
        val old = held
        held = null
        heldWords = emptyList()
        if (old == null) return null
        old.discarded = true
        return old.secret.takeIf { old.users == 0 }
    }
}
