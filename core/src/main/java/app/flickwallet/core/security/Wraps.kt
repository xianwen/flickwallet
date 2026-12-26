package app.flickwallet.core.security

import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.security.keystore.KeyExpiredException
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Date
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

interface WrapKeyOps {
    fun encryptCipher(): Cipher

    fun decryptCipher(iv: ByteArray?): Cipher

    fun delete()
}

class FingerprintWrap(val dir: File, private val ops: WrapKeyOps, private val io: DurableIo = DurableIo.Default) {
    val file = File(dir, FILE)

    val alive: Boolean get() = file.exists()

    fun encryptCipher(): Cipher = ops.encryptCipher()

    fun seal(cipher: Cipher, key: VaultKey) {
        val plain = key.bytesForWrap()
        val ct = try {
            cipher.doFinal(plain)
        } finally {
            plain.fill(0)
        }
        val iv = cipher.iv
        io.write(file, byteArrayOf(iv.size.toByte()) + iv + ct)
    }

    fun decryptCipher(): Cipher? {
        val b = io.read(file) ?: return null
        val n = b.firstOrNull()?.toInt()?.and(0xff) ?: return null.also { delete() }
        if (b.size < 1 + n + 16) return null.also { delete() }
        return try {
            ops.decryptCipher(b.copyOfRange(1, 1 + n))
        } catch (_: VaultException.KeyInvalidated) {
            delete()
            null
        }
    }

    fun open(cipher: Cipher): VaultKey {
        val b = io.read(file) ?: throw VaultException.NoBlob()
        val n = b[0].toInt() and 0xff
        val plain = try {
            cipher.doFinal(b, 1 + n, b.size - 1 - n)
        } catch (e: javax.crypto.AEADBadTagException) {
            throw VaultException.Corrupt()
        }
        return VaultKey.fromWrapBytes(plain)
    }

    fun delete() {
        runCatching { io.delete(file) }
        runCatching { ops.delete() }
    }

    companion object {
        const val FILE = "flick_fp_v2.bin"
    }
}

object WindowPolicy {
    const val WINDOW_MS = 7L * 24 * 3600 * 1000
    const val EARLY_END_MS = 24L * 3600 * 1000

    fun alive(nowWallMs: Long, startWallMs: Long): Boolean = nowWallMs >= startWallMs && nowWallMs - startWallMs <= WINDOW_MS

    fun endsOnCorrectPin(nowWallMs: Long, startWallMs: Long): Boolean = nowWallMs - startWallMs >= EARLY_END_MS
}

interface WindowKeyOps {
    fun create(validUntilWallMs: Long)

    fun encrypt(plain: ByteArray): ByteArray

    fun decryptCipher(): Cipher

    fun delete()
}

class WindowWrap(val dir: File, private val ops: WindowKeyOps, private val io: DurableIo = DurableIo.Default) {
    val file = File(dir, FILE)

    fun write(key: VaultKey, nowWallMs: Long) {
        runCatching { ops.delete() }
        ops.create(nowWallMs + WindowPolicy.WINDOW_MS)
        val plain = key.bytesForWrap()
        val ct = try {
            ops.encrypt(plain)
        } finally {
            plain.fill(0)
        }
        io.write(file, ByteBuffer.allocate(8).putLong(nowWallMs).array() + ct)
    }

    fun startedAt(): Long? = io.read(file)?.takeIf { it.size > 8 }?.let { ByteBuffer.wrap(it, 0, 8).long }

    fun check(nowWallMs: Long): Boolean {
        val start = startedAt() ?: return false.also { if (file.exists()) delete() }
        if (WindowPolicy.alive(nowWallMs, start)) return true
        delete()
        return false
    }

    fun decryptCipher(nowWallMs: Long): Cipher? {
        if (!check(nowWallMs)) return null
        return try {
            ops.decryptCipher()
        } catch (_: VaultException) {
            delete()
            null
        }
    }

    fun open(cipher: Cipher): VaultKey {
        val b = io.read(file) ?: throw VaultException.NoBlob()
        val plain = try {
            cipher.doFinal(b, 8, b.size - 8)
        } catch (e: java.security.GeneralSecurityException) {
            throw VaultException.Corrupt()
        }
        return VaultKey.fromWrapBytes(plain)
    }

    fun onCorrectPin(nowWallMs: Long) {
        val start = startedAt() ?: return
        if (WindowPolicy.endsOnCorrectPin(nowWallMs, start) || !WindowPolicy.alive(nowWallMs, start)) delete()
    }

    fun delete() {
        runCatching { io.delete(file) }
        runCatching { ops.delete() }
    }

    companion object {
        const val FILE = "flick_window_v2.bin"
    }
}

private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

class KeystoreFingerprintKey(private val alias: String = ALIAS) : WrapKeyOps {
    override fun encryptCipher(): Cipher = invalidation {
        delete()
        val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setUserAuthenticationRequired(true)
                    .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                    .setInvalidatedByBiometricEnrollment(true)
                    .build(),
            )
            generateKey()
        }
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
    }

    override fun decryptCipher(iv: ByteArray?): Cipher = invalidation {
        val key = keyStore().getKey(alias, null) as SecretKey? ?: throw VaultException.KeyInvalidated(null)
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)) }
    }

    override fun delete() {
        keyStore().let { if (it.containsAlias(alias)) it.deleteEntry(alias) }
    }

    companion object {
        const val ALIAS = "flick_fp_v2"

        const val AUTHENTICATORS = BIOMETRIC_STRONG
    }
}

class KeystoreWindowKey(private val alias: String = ALIAS) : WindowKeyOps {
    private val oaep = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)

    override fun create(validUntilWallMs: Long) {
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").run {
            initialize(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                    .setUserAuthenticationRequired(true)
                    .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                    .setInvalidatedByBiometricEnrollment(false)
                    .setKeyValidityEnd(Date(validUntilWallMs))
                    .build(),
            )
            generateKeyPair()
        }
    }

    override fun encrypt(plain: ByteArray): ByteArray {
        val pub = keyStore().getCertificate(alias)?.publicKey ?: throw VaultException.NoKey()
        val soft = KeyFactory.getInstance(pub.algorithm).generatePublic(X509EncodedKeySpec(pub.encoded))
        return Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding").run {
            init(Cipher.ENCRYPT_MODE, soft, oaep)
            doFinal(plain)
        }
    }

    override fun decryptCipher(): Cipher = invalidation {
        val key = keyStore().getKey(alias, null) as PrivateKey? ?: throw VaultException.KeyInvalidated(null)
        try {
            Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding").apply { init(Cipher.DECRYPT_MODE, key, oaep) }
        } catch (e: KeyExpiredException) {
            throw VaultException.KeyInvalidated(e)
        }
    }

    override fun delete() {
        keyStore().let { if (it.containsAlias(alias)) it.deleteEntry(alias) }
    }

    companion object {
        const val ALIAS = "flick_window_v2"
    }
}

private inline fun <T> invalidation(block: () -> T): T =
    try {
        block()
    } catch (e: KeyPermanentlyInvalidatedException) {
        throw VaultException.KeyInvalidated(e)
    }
