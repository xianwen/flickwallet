package app.flickwallet.core.security

import app.flickwallet.core.WalletSecret
import app.flickwallet.core.rust.walletSame

interface V1Store {
    fun ids(): List<Long>

    fun delete(id: Long)
}

class VaultMigration(private val vault: PinVault, private val v1: V1Store) {
    fun needed(): Boolean = !vault.hasPin() && v1.ids().isNotEmpty()

    fun migrate(pin: ByteArray, params: PinParams, opened: Map<Long, WalletSecret>, window: WindowWrap?, nowWallMs: Long): VaultKey {
        if (vault.hasPin()) throw AlreadyUpdated()
        val key = VaultKey.generate()
        var synced = true
        try {
            for ((id, s) in opened) {
                vault.sealSeed(key, id, s)
                vault.openSeed(key, id).use { back -> if (!walletSame(back.live(), s.live())) throw VaultException.Corrupt() }
            }
            if (opened.isNotEmpty() && window != null) runCatching { window.write(key, nowWallMs) }.onFailure { runCatching { window.delete() } }
            try {
                vault.setPin(pin, key, params)
            } catch (e: PinVault.PinIsCurrent) {
                synced = e !is PinVault.WrittenNotSynced
            }
        } catch (e: Throwable) {
            key.close()
            throw e
        }
        if (synced) opened.keys.forEach { runCatching { v1.delete(it) } }
        return key
    }

    class AlreadyUpdated : Exception("a PIN is already set; the update is done")

    fun cleanup(key: VaultKey) {
        for (id in v1.ids()) {
            if (vault.seedStatus(id) != PinVault.SeedStatus.CURRENT) continue
            val ok = runCatching { vault.openSeed(key, id).close() }.isSuccess
            if (ok) runCatching { v1.delete(id) }
        }
    }
}
