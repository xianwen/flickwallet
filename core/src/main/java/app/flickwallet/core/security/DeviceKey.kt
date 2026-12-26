package app.flickwallet.core.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

interface DeviceKeyOps {
    fun chain(input: ByteArray, n: Int): ByteArray

    fun ready(): Boolean = true
}

class KeystoreDeviceKey(private val alias: String = ALIAS) : DeviceKeyOps {
    private val keyStore: KeyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    override fun ready(): Boolean = keyStore.containsAlias(alias)

    override fun chain(input: ByteArray, n: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256").apply { init(key()) }
        var x = input
        repeat(n) {
            val next = mac.doFinal(x)
            if (x !== input) x.fill(0)
            x = next
        }
        return x
    }

    fun ensure() {
        if (!ready()) generate()
    }

    fun calibrate(budgetMs: Long = 100): Int {
        ensure()
        val mac = Mac.getInstance("HmacSHA256").apply { init(key()) }
        var x = ByteArray(32)
        mac.doFinal(x)
        var n = 0
        val start = System.nanoTime()
        val end = start + budgetMs * 1_000_000
        while (System.nanoTime() < end && n < 100_000) {
            x = mac.doFinal(x)
            n++
        }
        return n.coerceAtLeast(1)
    }

    fun delete() {
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    private fun key(): SecretKey = keyStore.getKey(alias, null) as SecretKey? ?: throw VaultException.NoKey()

    private fun generate() {
        try {
            generate(strongBox = true)
        } catch (_: StrongBoxUnavailableException) {
            generate(strongBox = false)
        } catch (_: java.security.ProviderException) {
            delete()
            generate(strongBox = false)
        }
    }

    private fun generate(strongBox: Boolean) {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setIsStrongBoxBacked(strongBox)
            .build()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
    }

    companion object {
        const val ALIAS = "flick_device_v2"
    }
}
