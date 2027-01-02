package app.flickwallet.model

import app.flickwallet.R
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
    private val activateNew: suspend (id: Long, gen: Long) -> Unit,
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
            return@withContext AppModel.AccountAdd.Duplicate(accounts._walletList.value.firstOrNull { it.groupId == groupId }?.let { GeneratedNames.of(it).name } ?: "")
        } catch (e: android.database.SQLException) {
            android.util.Log.w("FlickAccounts", "add account: not stored (${e.javaClass.simpleName})")
            return@withContext AppModel.AccountAdd.Failed(AppText(R.string.account_add_failed))
        } ?: return@withContext AppModel.AccountAdd.NeedsAuth
        opened(id, e, activate)
    }

    suspend fun restoreAccount(r: AppModel.RemovedAccount): AppModel.AccountAdd = withContext(Dispatchers.IO) {
        val id = accounts.newWalletId()
        val e = try {
            accounts.groups.addFromPool(r.groupId, id, System.currentTimeMillis(), name = r.name, index = r.index, position = r.position, nameN = r.nameN, nameAuto = r.nameAuto)
        } catch (_: android.database.sqlite.SQLiteConstraintException) {
            null
        } catch (e: android.database.SQLException) {
            android.util.Log.w("FlickAccounts", "restore account: not stored (${e.javaClass.simpleName})")
            null
        } ?: return@withContext AppModel.AccountAdd.Failed(AppText(R.string.account_restore_failed, r.name))
        opened(id, e, r.wasActive)
    }

    suspend fun addIndex(groupId: Long, index: Int): Long? = withContext(Dispatchers.IO) {
        val id = accounts.newWalletId()
        val e = try {
            accounts.groups.addFromPool(groupId, id, System.currentTimeMillis(), index = index, contiguous = true)
        } catch (_: android.database.sqlite.SQLiteConstraintException) {
            null
        } catch (e: android.database.SQLException) {
            android.util.Log.w("FlickAccounts", "import scan add: not stored (${e.javaClass.simpleName})")
            null
        } ?: return@withContext null
        (opened(id, e, activate = false) as? AppModel.AccountAdd.Added)?.id
    }

    suspend fun storeIndexes(groupId: Long, indexes: List<Int>): List<WalletEntry>? = withContext(Dispatchers.IO) {
        if (indexes.isEmpty()) return@withContext emptyList()
        val added = indexes.map { it to accounts.newWalletId() }
        accounts.groups.addAllFromPool(groupId, added, System.currentTimeMillis())
    }

    suspend fun openStored(entries: List<WalletEntry>) {
        for (e in entries) {
            try {
                opened(e.id, e, activate = false)
            } catch (x: kotlinx.coroutines.CancellationException) {
                throw x
            } catch (x: Exception) {
                android.util.Log.w("FlickImport", "import: account stored, open step failed (${x.javaClass.simpleName})")
            }
        }
    }

    private suspend fun opened(id: Long, e: WalletEntry, activate: Boolean): AppModel.AccountAdd {
        accounts.vaultIds = accounts.groups.vaultMap()
        runCatching {
            sync.openHistory(accounts.repoFor(id, e.address), imported = true)
        }
        hist.markImported(id)
        _newAccounts.value = _newAccounts.value + id
        if (activate) activateNew(id, e.gen) else accounts.reloadList()
        return AppModel.AccountAdd.Added(id)
    }

    suspend fun addAccountWithAuth(activity: Activity, groupId: Long, activate: Boolean = true, subtitle: String? = null): AppModel.AccountAdd {
        val vaultId = accounts.groups.vaultIds(groupId).firstOrNull() ?: return AppModel.AccountAdd.Failed(AppText(R.string.account_phrase_not_here))
        val gate = auth.gate
        if (withContext(Dispatchers.IO) { gate.vault.seedStatus(vaultId) } != PinVault.SeedStatus.CURRENT) {
            return AppModel.AccountAdd.Failed(AppText(R.string.account_enter_phrase_first))
        }
        val name = accounts.groups.groups().firstOrNull { it.id == groupId }?.let { GeneratedNames.of(it).name } ?: ""
        val key = gate.unlock(AppText(R.string.accounts_add), subtitle ?: name.takeIf { it.isNotEmpty() }) ?: return AppModel.AccountAdd.Cancelled
        try {
            withContext(Dispatchers.Default) {
                gate.vault.openSeed(key, vaultId).use { s -> keys.fillGroup(groupId, s) }
            }
        } catch (e: VaultException) {
            return AppModel.AccountAdd.Failed(e.message ?: AppText(R.string.account_vault_error))
        } finally {
            key.close()
        }
        return addAccount(groupId, activate).let { if (it == AppModel.AccountAdd.NeedsAuth) AppModel.AccountAdd.Failed(AppText(R.string.account_add_failed_named, name)) else it }
    }
}
