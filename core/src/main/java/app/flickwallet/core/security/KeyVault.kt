package app.flickwallet.core.security

import java.io.File
import javax.crypto.Cipher
import app.flickwallet.core.WalletSecret

class KeyVault internal constructor(private val aead: KeystoreAead, private val v2: File? = null) {
    constructor(dir: File, deviceSecure: () -> Boolean, walletId: Long = 1) :
        this(KeystoreAead(aliasFor(walletId), fileFor(dir, walletId), requireAuth = true, deviceSecure = deviceSecure), File(dir, "${PinVault.SEED_PREFIX}$walletId.bin"))

    val hasWallet: Boolean get() = aead.hasBlob

    fun encryptCipher(): Cipher = aead.encryptCipher()

    fun decryptCipher(): Cipher = aead.decryptCipher()

    fun store(cipher: Cipher, secret: WalletSecret) {
        val plain = secret.copyForStorage()
        try {
            aead.seal(cipher, plain)
        } finally {
            plain.fill(0)
        }
    }

    fun open(cipher: Cipher): WalletSecret = WalletSecret.fromStorage(aead.open(cipher))

    fun rekey() = aead.rekey()

    fun destroy() {
        v2?.delete()
        aead.destroy()
    }

    fun securityLevel(): Int? = aead.securityLevel()

    companion object {
        const val SEED_ALIAS = "flick_seed_v1"
        private const val FILE = "flick_seed_v1.bin"

        fun aliasFor(walletId: Long) = if (walletId == 1L) SEED_ALIAS else "${SEED_ALIAS}_w$walletId"

        fun fileFor(dir: File, walletId: Long) = File(dir, if (walletId == 1L) FILE else "flick_seed_v1_w$walletId.bin")

        fun destroyAll(dir: File) {
            dir.listFiles { f -> f.name.startsWith("flick_seed_v1") && f.name.endsWith(".bin") }?.forEach { it.delete() }
            val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            ks.aliases().toList().filter { it.startsWith(SEED_ALIAS) || it.startsWith("flick_seed_test") }.forEach { ks.deleteEntry(it) }
        }

        fun storedIds(dir: File): List<Long> =
            (v1Ids(dir) + if (PinVault.hasPin(dir)) PinVault.seedIds(dir) else emptyList()).distinct().sorted()

        fun v1Ids(dir: File): List<Long> =
            dir.listFiles()?.mapNotNull { f ->
                when {
                    f.name == FILE -> 1L
                    else -> Regex("""^flick_seed_v1_w(\d+)\.bin$""").find(f.name)?.groupValues?.get(1)?.toLongOrNull()
                }
            }?.filter { it > 0 }?.sorted() ?: emptyList()

        fun exists(dir: File, walletId: Long = 1): Boolean =
            fileFor(dir, walletId).exists() || (PinVault.hasPin(dir) && File(dir, "${PinVault.SEED_PREFIX}$walletId.bin").exists())

        internal fun forTest(dir: File, alias: String) = KeyVault(KeystoreAead(alias, File(dir, "$alias.bin"), requireAuth = false))

        fun forTesting(dir: File, walletId: Long = 1) =
            KeyVault(KeystoreAead(if (walletId == 1L) "flick_seed_test" else "flick_seed_test_w$walletId", fileFor(dir, walletId), requireAuth = false), File(dir, "${PinVault.SEED_PREFIX}$walletId.bin"))
    }
}

class EndpointSecrets(dir: File, file: String = FILE, alias: String = ALIAS) {
    private val aead = KeystoreAead(alias, File(dir, file), requireAuth = false)

    fun save(value: String) {
        val bytes = value.toByteArray()
        try {
            aead.seal(aead.encryptCipher(), bytes)
        } finally {
            bytes.fill(0)
        }
    }

    val exists: Boolean get() = aead.hasBlob

    fun load(): String? = if (!aead.hasBlob) null else aead.open(aead.decryptCipher()).let { b -> String(b).also { b.fill(0) } }

    fun destroy() = aead.destroy()

    companion object {
        const val ALIAS = "flick_endpoint_v1"
        const val FILE = "flick_endpoint_v1.bin"

        const val BTC_SERVER_FILE = "flick_btc_server_v1.bin"
        const val BTC_SERVER_ALIAS = "flick_btc_server_v1"
    }
}
