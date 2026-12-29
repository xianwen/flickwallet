package app.flickwallet.core.security

import java.io.File
import java.io.IOException
import app.flickwallet.core.CoreFailure
import app.flickwallet.core.FlickCore
import app.flickwallet.core.WalletSecret
import app.flickwallet.core.rust.KdfParams
import app.flickwallet.core.rust.PinDerivation
import app.flickwallet.core.rust.pinWrapKeyId
import app.flickwallet.core.rust.pinWrapParams
import app.flickwallet.core.rust.seedBlobKeyId

import app.flickwallet.core.rust.pinIsWeak
data class PinParams(val mKib: Int, val t: Int, val chain: Int) {
    internal fun kdf() = KdfParams(mKib.toUInt(), t.toUInt(), 1u, chain.toUInt())

    companion object {
        val NORMAL = PinParams(46 * 1024, 1, 1)

        val LOW_MEMORY = PinParams(19 * 1024, 2, 1)
    }
}

class PinVault(val dir: File, private val device: DeviceKeyOps, private val clock: LimiterClock, private val io: DurableIo = DurableIo.Default) {
    sealed interface PinTry {
        class Ok(val key: VaultKey, val wrongBefore: Int) : PinTry

        data class Wrong(val count: Int, val waitMs: Long) : PinTry

        data class Waiting(val msLeft: Long) : PinTry

        data object StorageFailed : PinTry

        data object Unusable : PinTry
    }

    sealed interface OldPinTry {
        class Ok(val key: VaultKey, val idHex: String) : OldPinTry

        data object Wrong : OldPinTry

        data class Waiting(val msLeft: Long) : OldPinTry

        data object StorageFailed : OldPinTry

        data object None : OldPinTry
    }

    enum class SeedStatus {
        CURRENT,

        OLD,

        NONE,
    }

    private val pinFile = File(dir, PIN_FILE)

    val limiter = PinLimiter(File(dir, LIMIT_FILE), clock, io)

    fun hasPin(): Boolean = pinFile.exists()

    fun currentKeyId(): ByteArray? = io.read(pinFile)?.let { runCatching { pinWrapKeyId(it) }.getOrNull() }

    fun setPin(pin: ByteArray, key: VaultKey, params: PinParams, replacing: Boolean = false) {
        val current = currentKeyId()
        if (!replacing && current != null && !current.contentEquals(key.id) && seedIds().any { seedKeyId(it)?.contentEquals(current) == true }) {
            throw VaultException.Stranded()
        }
        val blob = derive(PinDerivation.forNew(pin, params.kdf()), params.chain) { d, chain -> d.wrap(key.live(), chain) }
        if (hasPin()) {
            val synced = writeWrap(blob)
            val counted = limiter.reset()
            if (!synced) throw WrittenNotSynced()
            if (!counted) throw CountNotReset()
        } else {
            if (!limiter.reset()) throw IOException("could not write the limiter")
            if (!writeWrap(blob)) throw WrittenNotSynced()
        }
    }

    private fun writeWrap(blob: ByteArray): Boolean {
        try {
            io.write(pinFile, blob)
            return true
        } catch (e: IOException) {
            val back = try {
                io.read(pinFile)
            } catch (_: IOException) {
                throw WriteUnconfirmed(e)
            }
            if (back == null || !back.contentEquals(blob)) throw e
            return false
        }
    }

    class WriteUnconfirmed(cause: IOException) : IOException("the PIN wrap write failed and could not be read back", cause)

    sealed class PinIsCurrent(message: String) : IOException(message)

    class CountNotReset : PinIsCurrent("the new PIN is set; its count was not reset")

    class WrittenNotSynced : PinIsCurrent("the new PIN is set; its write was not synced")

    fun tryPin(pin: ByteArray): PinTry {
        val blob = io.read(pinFile) ?: return PinTry.Unusable
        val params = runCatching { pinWrapParams(blob) }.getOrNull() ?: return PinTry.Unusable
        if (!device.ready()) return PinTry.Unusable
        return when (val r = limiter.attempt { unwrapOrNotTried(pin, blob, params) }) {
            is PinLimiter.Attempt.Ok -> PinTry.Ok(r.value, r.wrongBefore)
            is PinLimiter.Attempt.Wrong -> PinTry.Wrong(r.count, r.waitMs)
            is PinLimiter.Attempt.Waiting -> PinTry.Waiting(r.msLeft)
            PinLimiter.Attempt.StorageFailed -> PinTry.StorageFailed
            PinLimiter.Attempt.NotTried -> PinTry.Unusable
        }
    }

    fun seedFile(vaultId: Long): File = File(dir, "$SEED_PREFIX$vaultId.bin")

    fun sealSeed(key: VaultKey, vaultId: Long, secret: WalletSecret) {
        val blob = FlickCore.rust { key.live().sealWallet(vaultId.toULong(), secret.live()) }
        io.write(seedFile(vaultId), blob)
    }

    fun openSeed(key: VaultKey, vaultId: Long): WalletSecret {
        val blob = io.read(seedFile(vaultId)) ?: throw VaultException.NoBlob()
        val id = runCatching { seedBlobKeyId(blob) }.getOrNull() ?: throw VaultException.Corrupt()
        if (!id.contentEquals(key.id)) throw VaultException.Stranded()
        return try {
            WalletSecret(FlickCore.rust { key.live().openWallet(vaultId.toULong(), blob) })
        } catch (_: CoreFailure) {
            throw VaultException.Corrupt()
        }
    }

    fun seedStatus(vaultId: Long): SeedStatus {
        val id = seedKeyId(vaultId) ?: return SeedStatus.NONE
        return if (id.contentEquals(currentKeyId())) SeedStatus.CURRENT else SeedStatus.OLD
    }

    fun seedKeyId(vaultId: Long): ByteArray? = io.read(seedFile(vaultId))?.let { runCatching { seedBlobKeyId(it) }.getOrNull() }

    fun seedIds(): List<Long> = seedIds(dir)

    private fun liveSeedIds(): List<Long> {
        val hidden = try {
            SecretWipe.hiddenIn(dir, io)
        } catch (_: SecretWipe.Unreadable) {
            emptySet()
        }
        return seedIds().filter { "$SEED_PREFIX$it.bin" !in hidden }
    }

    fun deleteSeed(vaultId: Long) = io.delete(seedFile(vaultId))

    fun oldVaults(): List<String> {
        val current = currentKeyId()?.toHex()
        return oldFiles().filter { it != current }
    }

    private fun oldFiles(): List<String> =
        dir.listFiles()?.mapNotNull { OLD_RE.find(it.name)?.groupValues?.get(1) }?.sorted() ?: emptyList()

    fun oldLimiter(idHex: String) = PinLimiter(File(dir, "$OLD_PREFIX$idHex.lim"), clock, io)

    fun oldVaultOf(vaultId: Long): String? = seedKeyId(vaultId)?.toHex()?.takeIf { it in oldVaults() }

    fun tryOldPin(pin: ByteArray): OldPinTry {
        val olds = oldVaults()
        if (olds.isEmpty()) return OldPinTry.None
        if (!device.ready()) return OldPinTry.None
        var shortest = Long.MAX_VALUE
        var failed = false
        var tried = false
        for (hex in olds) {
            val blob = io.read(File(dir, "$OLD_PREFIX$hex.bin")) ?: continue
            val params = runCatching { pinWrapParams(blob) }.getOrNull() ?: continue
            when (val r = oldLimiter(hex).attempt { unwrapOrNotTried(pin, blob, params) }) {
                is PinLimiter.Attempt.Ok -> return OldPinTry.Ok(r.value, hex)
                is PinLimiter.Attempt.Wrong -> tried = true
                is PinLimiter.Attempt.Waiting -> shortest = minOf(shortest, r.msLeft)
                PinLimiter.Attempt.StorageFailed -> failed = true
                PinLimiter.Attempt.NotTried -> Unit
            }
        }
        return when {
            tried -> OldPinTry.Wrong
            failed -> OldPinTry.StorageFailed
            shortest != Long.MAX_VALUE -> OldPinTry.Waiting(shortest)
            else -> OldPinTry.Wrong
        }
    }

    fun moveOldVault(old: VaultKey, current: VaultKey) {
        val oldId = old.id
        for (id in liveSeedIds()) {
            if (seedKeyId(id)?.contentEquals(oldId) != true) continue
            openSeed(old, id).use { s -> sealSeed(current, id, s) }
        }
        pruneOldVaults()
    }

    fun pruneOldVaults() {
        val used = liveSeedIds().mapNotNull { seedKeyId(it)?.toHex() }.toSet()
        val current = currentKeyId()?.toHex()
        for (hex in oldFiles()) {
            if (hex in used && hex != current) continue
            io.delete(File(dir, "$OLD_PREFIX$hex.bin"))
            io.delete(File(dir, "$OLD_PREFIX$hex.lim"))
        }
    }

    fun resetWithPhrase(pin: ByteArray, params: PinParams, secret: WalletSecret, matched: List<Long>): VaultKey {
        io.read(pinFile)?.let { blob ->
            val cur = runCatching { pinWrapKeyId(blob) }.getOrNull()
            if (cur != null && seedIds().any { seedKeyId(it)?.contentEquals(cur) == true }) {
                val hex = cur.toHex()
                val lim = File(dir, "$OLD_PREFIX$hex.lim")
                if (!lim.exists()) io.write(lim, limiter.snapshot())
                val bin = File(dir, "$OLD_PREFIX$hex.bin")
                if (!bin.exists()) io.write(bin, blob)
            }
        }
        val key = VaultKey.generate()
        try {
            var synced = true
            try {
                setPin(pin, key, params, replacing = true)
            } catch (e: PinIsCurrent) {
                synced = e !is WrittenNotSynced
            }
            matched.forEach { sealSeed(key, it, secret) }
            if (synced) pruneOldVaults()
        } catch (e: Throwable) {
            key.close()
            throw e
        }
        return key
    }

    fun destroyAll() {
        dir.listFiles { f -> f.name.startsWith("flick_pin_") || f.name.startsWith(SEED_PREFIX) }?.forEach { runCatching { io.delete(it) } }
    }

    private fun unwrapOrNotTried(pin: ByteArray, blob: ByteArray, params: KdfParams): VaultKey? =
        try {
            unwrap(pin, blob, params)
        } catch (_: VaultException) {
            throw PinLimiter.NotTried()
        } catch (_: CoreFailure) {
            throw PinLimiter.NotTried()
        } catch (_: java.security.GeneralSecurityException) {
            throw PinLimiter.NotTried()
        } catch (_: java.security.ProviderException) {
            throw PinLimiter.NotTried()
        }

    private fun unwrap(pin: ByteArray, blob: ByteArray, params: KdfParams): VaultKey? =
        try {
            derive(PinDerivation.forWrap(pin, blob), params.chain.toInt()) { d, chain -> VaultKey(d.unwrap(blob, chain)) }
        } catch (_: CoreFailure.WrongKey) {
            null
        }

    private inline fun <T> derive(make: PinDerivation, chainLen: Int, finish: (PinDerivation, ByteArray) -> T): T =
        FlickCore.rust {
            make.use { d ->
                val input = d.chainInput()
                val out = device.chain(input, chainLen)
                input.fill(0)
                try {
                    finish(d, out)
                } finally {
                    out.fill(0)
                }
            }
        }

    companion object {
        const val PIN_FILE = "flick_pin_v2.bin"
        const val LIMIT_FILE = "flick_pin_v2.lim"
        const val SEED_PREFIX = "flick_seed_v2_w"
        const val OLD_PREFIX = "flick_pin_old_"
        private val OLD_RE = Regex("""^flick_pin_old_([0-9a-f]{32})\.bin$""")
        private val SEED_RE = Regex("""^flick_seed_v2_w(\d+)\.bin$""")

        fun hasPin(dir: File): Boolean = File(dir, PIN_FILE).exists()

        fun isWeak(pin: String): Boolean = pinIsWeak(pin)

        fun seedIds(dir: File): List<Long> =
            dir.listFiles()?.mapNotNull { SEED_RE.find(it.name)?.groupValues?.get(1)?.toLongOrNull() }?.filter { it > 0 }?.sorted() ?: emptyList()
    }
}
