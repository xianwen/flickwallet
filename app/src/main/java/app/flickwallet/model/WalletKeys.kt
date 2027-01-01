package app.flickwallet.model

import app.flickwallet.R
import android.app.Activity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.flickwallet.core.CoreFailure
import app.flickwallet.core.FlickCore
import app.flickwallet.core.Network
import app.flickwallet.core.WalletSecret
import app.flickwallet.core.security.VaultException
import app.flickwallet.data.store.WalletRepository

import app.flickwallet.core.security.PinVault
internal class WalletKeys(
    private val scope: CoroutineScope,
    private val accounts: AccountSession,
    private val auth: AuthGate,
    private val pool: AccountPool,
    private val coreNetwork: Network,
) {
    internal val _keyInvalidated = MutableStateFlow(false)
    val keyInvalidated: StateFlow<Boolean> = _keyInvalidated

    fun markKeyInvalidated() {
        scope.launch { checkKeys() }
    }

    private val keyLock = Mutex()

    private val goneVaults = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    suspend fun checkKeys() = withContext(Dispatchers.IO) {
        if (!auth.gate.hasPin()) return@withContext
        if (!keyLock.tryLock()) return@withContext
        try {
            val byVault = accounts._walletList.value.filter { it.address != null && !it.watch && it.id !in accounts.removedIds }.groupBy { accounts.vaultIds[it.id] ?: it.id }
            for ((vaultId, members) in byVault) {
                val gone = auth.gate.needsPhrase(members.first().id)
                if (gone) goneVaults += vaultId else goneVaults -= vaultId
                members.forEach { e -> runCatching { accounts.repoFor(e.id, e.address).putMeta(WalletRepository.META_KEY_INVALIDATED, if (gone) "1" else "0") } }
            }
        } finally {
            keyLock.unlock()
        }
        loadKeyFlag()
    }

    internal suspend fun loadKeyFlag() = withContext(Dispatchers.IO) {
        val w = accounts._wallet.value
        val stranded = w != null && auth.gate.stranded(w.id)
        val gone = w != null && w.address != null && auth.gate.hasPin() && auth.gate.needsPhrase(w.id)
        if (accounts._wallet.value?.id != w?.id) return@withContext
        _stranded.value = stranded
        _keyInvalidated.value = gone
    }

    fun onActiveChanged(id: Long) {
        _keyInvalidated.value = (accounts.vaultIds[id] ?: id) in goneVaults
    }

    internal val _stranded = MutableStateFlow(false)

    val stranded: StateFlow<Boolean> = _stranded

    suspend fun rekey(activity: Activity, phrase: String, onMatched: suspend () -> Unit = {}): String? = keyLock.withLock { rekeyLocked(activity, phrase, onMatched) }

    private suspend fun rekeyLocked(activity: Activity, phrase: String, onMatched: suspend () -> Unit): String? {
        val w = accounts._wallet.value ?: return AppText(R.string.rekey_no_wallet)
        if (w.watch) return AppText(R.string.watch_only_no_phrase)
        val secret = try {
            withOwned(WalletSecret::close, Dispatchers.Default) { FlickCore.importPhrase(phrase) }
        } catch (_: CoreFailure) {
            return AppText(R.string.rekey_invalid_phrase)
        }
        secret.use { s ->
            val (groupAddress, own) = withContext(Dispatchers.Default) {
                val list = FlickCore.deriveAccounts(s, coreNetwork, listOf(0, w.index).distinct())
                list.first { it.index == 0 }.address to list.first { it.index == w.index }.address
            }
            val match = if (w.groupAddress != null) groupAddress.equals(w.groupAddress, ignoreCase = true) else own.equals(w.address, ignoreCase = true)
            if (!match) {
                return AppText(R.string.rekey_other_wallet)
            }
            onMatched()
            if (w.groupAddress == null) accounts.wallets.setGroupAddress(w.id, groupAddress)
            val others = withContext(Dispatchers.Default) {
                accounts._walletList.value.filter { e ->
                    e.id != w.id && e.address != null && !e.watch && (
                        e.groupAddress?.equals(groupAddress, ignoreCase = true)
                            ?: (e.accountIndex?.let { i -> FlickCore.deriveAccounts(s, coreNetwork, listOf(i)).single().address.equals(e.address, ignoreCase = true) } == true)
                        )
                }
            }
            others.filter { it.groupAddress == null }.forEach { runCatching { accounts.wallets.setGroupAddress(it.id, groupAddress) } }
            val targets = withContext(Dispatchers.IO) {
                (listOf(w.id) + others.map { it.id })
                    .map { accounts.vaultIds[it] ?: it }.distinct()
                    .filter { auth.gate.vault.seedStatus(it) != PinVault.SeedStatus.CURRENT }
            }
            val key = if (targets.isEmpty()) null else auth.gate.unlock(AppText(R.string.rekey_turn_on_send)) ?: return AppText(R.string.rekey_not_saved_retry)
            if (key != null) try {
                withContext(Dispatchers.IO) {
                    for (v in targets) {
                        auth.gate.vault.sealSeed(key, v, s)
                        runCatching { auth.gate.v1.delete(v) }
                    }
                    auth.gate.vault.pruneOldVaults()
                }
            } catch (e: Exception) {
                return AppText(R.string.rekey_not_saved_storage)
            } finally {
                key.close()
            }
            targets.forEach { goneVaults -= it }
            (listOf(w.id to w.address) + others.map { it.id to it.address!! }).forEach { (sid, sa) -> runCatching { accounts.repoFor(sid, sa).putMeta(WalletRepository.META_KEY_INVALIDATED, "0") } }
            loadKeyFlag()
            (listOf(w.id) + others.map { it.id }).distinctBy { id -> accounts._walletList.value.firstOrNull { it.id == id }?.groupId ?: -id }.forEach { pool.fillPool(it, s) }
        }
        return null
    }

    suspend fun useOldPin(): String? {
        val old = auth.gate.request(PadRequest(PadKind.OLD_PIN, AppText(R.string.pin_use_old))) ?: return "cancelled"
        try {
            val current = auth.gate.unlock(AppText(R.string.rekey_turn_on_send)) ?: return "cancelled"
            current.use { c -> withContext(Dispatchers.IO) { auth.gate.vault.moveOldVault(old, c) } }
        } catch (e: Exception) {
            return AppText(R.string.rekey_not_saved_storage)
        } finally {
            old.close()
        }
        loadKeyFlag()
        return null
    }

    private fun phraseAccount(groupId: Long?): WalletInfo? {
        val active = accounts._wallet.value
        if (groupId == null) return active?.takeIf { !it.watch }
        val members = accounts.walletAccounts(groupId).filter { it.address != null && !it.watch }
        return if (active != null && members.any { it.id == active.id }) active else members.firstOrNull()?.let(accounts::infoOf)
    }

    fun knownGoneAccount(groupId: Long?): Long? {
        val w = phraseAccount(groupId) ?: return null
        if (accounts._walletList.value.firstOrNull { it.id == w.id }?.hidden == true) return null
        val gone = (accounts.vaultIds[w.id] ?: w.id) in goneVaults || (w.id == accounts._wallet.value?.id && _keyInvalidated.value)
        return if (gone) w.id else null
    }

    fun noteGroupAddress(w: WalletInfo, secret: WalletSecret) {
        if (w.groupAddress != null) return
        val id0 = runCatching { FlickCore.deriveAccounts(secret, coreNetwork, listOf(0)).single().address }.getOrNull() ?: return
        scope.launch { runCatching { accounts.wallets.setGroupAddress(w.id, id0) } }
    }

    suspend fun revealPhrase(activity: Activity, groupId: Long? = null, subtitle: String? = null): PhraseReveal {
        val w = phraseAccount(groupId)
        if (groupId != null && w == null) return PhraseReveal.Failed(PhraseReveal.NOT_SHOWN)
        val id = w?.id ?: accounts.activeId
        val secret = try {
            auth.gate.openSecret(id, AppText(R.string.phrase_show_title), subtitle)
        } catch (_: VaultException) {
            val vaultId = accounts.vaultIds[id] ?: id
            goneVaults += vaultId
            accounts._walletList.value.filter { it.address != null && !it.watch && (accounts.vaultIds[it.id] ?: it.id) == vaultId }
                .forEach { e -> runCatching { accounts.repoFor(e.id, e.address).putMeta(WalletRepository.META_KEY_INVALIDATED, "1") } }
            loadKeyFlag()
            val hidden = w != null && accounts._walletList.value.firstOrNull { it.id == w.id }?.hidden == true
            val why = if (auth.gate.stranded(id)) SendReason.KEY_OLD_PIN else SendReason.KEY_CHANGED
            return if (hidden) PhraseReveal.Failed(SendReasons.line(why)) else PhraseReveal.KeyChanged(w?.id)
        } ?: return PhraseReveal.Cancelled
        return withContext(Dispatchers.Default) {
            secret.use { secret ->
                if (w != null && w.groupAddress == null) runCatching { accounts.wallets.setGroupAddress(w.id, FlickCore.deriveAccounts(secret, coreNetwork, listOf(0)).single().address) }
                if (w != null) pool.fillPool(w.id, secret)
                val idx = FlickCore.wordIndices(secret)
                val list = FlickCore.wordlist
                PhraseReveal.Words(idx.map { list[it] }.also { idx.fill(0) })
            }
        }
    }
}
