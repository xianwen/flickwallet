package app.flickwallet.model

import android.app.Activity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import app.flickwallet.core.WalletSecret
import app.flickwallet.core.security.VaultException
import app.flickwallet.data.sync.SyncEngine

import app.flickwallet.core.security.PinVault
import app.flickwallet.data.store.WalletEntry
internal class AccountPool(
    private val accounts: AccountSession,
    private val auth: AuthGate,
    private val syncOf: () -> SyncEngine,
    private val hist: HistoryCoordinator,
    private val activateNew: suspend (Long) -> Unit,
    private val keys: KeyFill,
) {
    private val sync: SyncEngine get() = syncOf()

    private val _newAccounts = MutableStateFlow<Set<Long>>(emptySet())
    val newAccounts: StateFlow<Set<Long>> = _newAccounts

    fun fillPool(accountId: Long, secret: WalletSecret): Job? = keys.fillPool(accountId, secret)

    internal suspend fun awaitPoolFills() = keys.awaitFills()

    suspend fun addAccount(groupId: Long, activate: Boolean = true): AppModel.AccountAdd = withContext(Dispatchers.IO) {
        val id = accounts.newWalletId()
        val e = try {
            accounts.groups.addFromPool(groupId, id, System.currentTimeMillis())
        } catch (_: android.database.sqlite.SQLiteConstraintException) {
            return@withContext AppModel.AccountAdd.Duplicate(accounts._walletList.value.firstOrNull { it.groupId == groupId }?.name ?: "")
        } ?: return@withContext AppModel.AccountAdd.NeedsAuth
        opened(id, e, activate)
    }

    suspend fun restoreAccount(r: AppModel.RemovedAccount): AppModel.AccountAdd = withContext(Dispatchers.IO) {
        val id = accounts.newWalletId()
        val e = try {
            accounts.groups.addFromPool(r.groupId, id, System.currentTimeMillis(), name = r.name, index = r.index, position = r.position)
        } catch (_: android.database.sqlite.SQLiteConstraintException) {
            null
        } ?: return@withContext AppModel.AccountAdd.Failed("Couldn't restore ${r.name}.")
        opened(id, e, r.wasActive)
    }

    private suspend fun opened(id: Long, e: WalletEntry, activate: Boolean): AppModel.AccountAdd {
        accounts.vaultIds = accounts.groups.vaultMap()
        runCatching {
            sync.openHistory(accounts.repoFor(id, e.address), imported = true)
        }
        hist.markImported(id)
        _newAccounts.value = _newAccounts.value + id
        if (activate) activateNew(id) else accounts.publishList(accounts.wallets.list())
        return AppModel.AccountAdd.Added(id)
    }

    suspend fun addAccountWithAuth(activity: Activity, groupId: Long, activate: Boolean = true, subtitle: String? = null): AppModel.AccountAdd {
        val vaultId = accounts.groups.vaultIds(groupId).firstOrNull() ?: return AppModel.AccountAdd.Failed("This wallet's phrase is not on this phone.")
        val gate = auth.gate
        if (withContext(Dispatchers.IO) { gate.vault.seedStatus(vaultId) } != PinVault.SeedStatus.CURRENT) {
            return AppModel.AccountAdd.Failed("Enter this wallet's phrase first.")
        }
        val name = accounts.groups.groups().firstOrNull { it.id == groupId }?.name ?: ""
        val key = gate.unlock("Add account", subtitle ?: name.takeIf { it.isNotEmpty() }) ?: return AppModel.AccountAdd.Cancelled
        try {
            withContext(Dispatchers.Default) {
                gate.vault.openSeed(key, vaultId).use { s -> keys.fillGroup(groupId, s) }
            }
        } catch (e: VaultException) {
            return AppModel.AccountAdd.Failed(e.message ?: "Vault error")
        } finally {
            key.close()
        }
        return addAccount(groupId, activate).let { if (it == AppModel.AccountAdd.NeedsAuth) AppModel.AccountAdd.Failed("Couldn't add an account to $name.") else it }
    }
}
