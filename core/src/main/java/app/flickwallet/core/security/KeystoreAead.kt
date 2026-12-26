package app.flickwallet.core.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

class KeystoreAead(
    private val alias: String,
    private val file: File,
    private val requireAuth: Boolean,
    private val deviceSecure: () -> Boolean = { true },
) {
    @Volatile private var opened: Blob? = null
    private val keyStore: KeyStore by lazy { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) } }

    val hasBlob: Boolean get() = file.exists()

    fun encryptCipher(): Cipher = withInvalidation {
        if (requireAuth && !deviceSecure()) throw VaultException.NoScreenLock()
        Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key(create = true)) }
    }

    fun decryptCipher(): Cipher = withInvalidation {
        val blob = readBlob()
        val key = key(create = false) ?: throw VaultException.KeyInvalidated(null)
        opened = blob
        Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, blob.iv)) }
    }

    fun seal(cipher: Cipher, plaintext: ByteArray) {
        cipher.updateAAD(aad())
        val ciphertext = cipher.doFinal(plaintext)
        val iv = cipher.iv
        val out = ByteArray(2 + iv.size + ciphertext.size)
        out[0] = VERSION
        out[1] = iv.size.toByte()
        iv.copyInto(out, 2)
        ciphertext.copyInto(out, 2 + iv.size)
        writeAtomically(out)
    }

    fun open(cipher: Cipher): ByteArray {
        val blob = opened ?: readBlob()
        cipher.updateAAD(aad())
        return try {
            cipher.doFinal(blob.ciphertext)
        } catch (_: javax.crypto.AEADBadTagException) {
            throw VaultException.Corrupt()
        }
    }

    fun destroy() {
        file.delete()
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    fun rekey() {
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    fun securityLevel(): Int? {
        val key = key(create = false) ?: return null
        val info = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE).getKeySpec(key, KeyInfo::class.java) as KeyInfo
        return info.securityLevel
    }

    private fun key(create: Boolean): SecretKey? {
        (keyStore.getKey(alias, null) as SecretKey?)?.let { return it }
        if (!create) return null
        return try {
            generate(strongBox = true)
        } catch (_: StrongBoxUnavailableException) {
            generate(strongBox = false)
        } catch (_: java.security.ProviderException) {
            if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
            generate(strongBox = false)
        }
    }

    private fun generate(strongBox: Boolean): SecretKey {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .setIsStrongBoxBacked(strongBox)
            .apply {
                if (requireAuth) {
                    setUserAuthenticationRequired(true)
                    setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                    setUnlockedDeviceRequired(true)
                    setInvalidatedByBiometricEnrollment(false)
                }
            }
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    private class Blob(val iv: ByteArray, val ciphertext: ByteArray)

    private fun readBlob(): Blob {
        if (!file.exists()) throw VaultException.NoBlob()
        val bytes = android.util.AtomicFile(file).readFully()
        if (bytes.size < 2 || bytes[0] != VERSION) throw VaultException.Corrupt()
        val ivLen = bytes[1].toInt() and 0xff
        if (ivLen != IV_BYTES || bytes.size < 2 + ivLen + TAG_BITS / 8) throw VaultException.Corrupt()
        return Blob(bytes.copyOfRange(2, 2 + ivLen), bytes.copyOfRange(2 + ivLen, bytes.size))
    }

    private fun aad(): ByteArray = "flick:$alias:v$VERSION".toByteArray()

    @Synchronized
    private fun writeAtomically(bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val atomic = android.util.AtomicFile(file)
        val out = atomic.startWrite()
        try {
            out.write(bytes)
            atomic.finishWrite(out)
        } catch (e: java.io.IOException) {
            atomic.failWrite(out)
            throw VaultException.WriteFailed()
        }
    }

    private inline fun <T> withInvalidation(block: () -> T): T =
        try {
            block()
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw VaultException.KeyInvalidated(e)
        }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
        private const val IV_BYTES = 12
        private const val VERSION: Byte = 1
    }
}

sealed class VaultException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class NoBlob : VaultException("nothing stored")
    class NoKey : VaultException("the Keystore key is missing")
    class Corrupt : VaultException("stored data is not readable")
    class WriteFailed : VaultException("could not write the vault file")

    class KeyInvalidated(cause: Throwable?) : VaultException("the Keystore key was invalidated or removed", cause)

    class Stranded : VaultException("sealed under an old PIN")

    class NoScreenLock : VaultException("the device has no screen lock")
}
