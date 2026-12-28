package app.flickwallet.model

import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.flickwallet.FlickApp
import app.flickwallet.core.security.KeyVault
import app.flickwallet.data.live.PendingJobs
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.WalletRepository

import app.flickwallet.core.ChainKind
import app.flickwallet.data.chain.ChainRegistry
import app.flickwallet.data.history.HistoryJobs
import app.flickwallet.data.live.CheckedStore
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.sync.SyncJobs
import app.flickwallet.notify.TxNotifier
internal class AccountRemoval(
    private val app: FlickApp,
    private val prefsOf: () -> SharedPreferences,
    private val storeOf: () -> Store,
    private val accounts: AccountSession,
    private val liveSync: LiveSync,
    private val btcw: BtcWiring,
    private val chainsOf: () -> ChainRegistry,
    private val hist: HistoryCoordinator,
    private val homeState: HomeState,
    private val rows: ActivityRows,
    private val checked: CheckedStore,
    private val sends: SendSessions,
    private val notifierOf: () -> TxNotifier,
    private val endpointsOf: () -> Endpoints,
    private val clearLastRemoved: () -> Unit,
    private val setActive: (WalletEntry, Long?) -> Unit,
    private val onRemoving: (Long) -> Unit = {},
) {
    private val prefs: SharedPreferences get() = prefsOf()
    private val store: Store get() = storeOf()
    private val notifier: TxNotifier get() = notifierOf()
    private val endpoints: Endpoints get() = endpointsOf()

    val removedName = MutableStateFlow<String?>(null)

    suspend fun walletHasFunds(groupId: Long): Boolean = hasFunds(accounts.walletAccounts(groupId))

    suspend fun activeWalletHasFunds(): Boolean = hasFunds(accounts.activeWalletAccounts())

    private suspend fun hasFunds(members: List<WalletEntry>): Boolean = withContext(Dispatchers.IO) {
        members.any { e ->
            val b = accounts.repoFor(e.id, e.address).balances()
            val others = accounts.groups.keys(e.id).filterKeys { it != ChainKind.ETH }.values
                .map { k -> WalletRepository(store, e.id).also { r -> r.address = k.address }.balances() }
            val unread = b.isEmpty() || others.any { it.isEmpty() }
            unread || (others + b).any { m -> m.values.any { it.units.signum() > 0 } }
        }
    }

    suspend fun walletHasSendInProgress(groupId: Long): Boolean =
        accounts.walletAccounts(groupId).any { e -> e.address != null && accounts.hasSendInProgress(e.id, e.address!!) }

    suspend fun activeHasFunds(): Boolean = accounts.repo.balances().let { b ->
        b.isEmpty() || b.values.any { it.units.signum() > 0 }
    }

    @androidx.annotation.VisibleForTesting
    internal var removeHook: (suspend (String) -> Unit)? = null

    suspend fun removeActive(): AppModel.RemoveResult {
        val w = accounts._wallet.value ?: return AppModel.RemoveResult.Blocked
        val rest = accounts._walletList.value.filter { it.id != w.id && it.address != null }
        if (rest.isEmpty()) {
            if (accounts.otherPhrasesStored(except = w.id)) return AppModel.RemoveResult.Blocked
            removeWallet()
            return AppModel.RemoveResult.Wiped
        }
        val prev = ActiveWallet.previous(prefs)
        val next = rest.firstOrNull { it.id == prev } ?: rest.first()
        accounts.markRemoved(listOf(w.id))
        sends.endSend()
        withContext(Dispatchers.Main) { setActive(next, null) }
        withContext(Dispatchers.IO) {
            liveSync.engineOrNull?.let { e -> liveSync.syncWallets() }
            removeHook?.invoke("engine-dropped")
            removeHook?.invoke("awaiting-batches")
            liveSync.engineOrNull?.awaitIdle()
            hist.dropBackfill(w.id)
            homeState.forgetHome(w.id)
            rows.forget(w.id)
            checked.forget(w.id)
            liveSync.forget(w.id)
            homeState.forgetSnapshot(w.id)
            val gone = runCatching { accounts.groups.detachAccount(w.id) }.getOrDefault(emptyList())
            gone.forEach { vid -> runCatching { accounts.vaultById(vid).destroy() } }
            accounts.wallets.removeRows(w.id)
            accounts.regroup()
            runCatching { notifier.clearWallet(w.id) }
            removeHook?.invoke("rows-removed")
            accounts.dropRepo(w.id)
            accounts.snapshotFor(w.id).delete()
            accounts.publishList(accounts.wallets.list())
        }
        removedName.value = w.name
        return AppModel.RemoveResult.Removed(w.name)
    }

    private val removeOne = kotlinx.coroutines.sync.Mutex()

    suspend fun removeAccount(id: Long): AppModel.AccountRemove = removeOne.withLock {
        val list = accounts._walletList.value
        val e = list.firstOrNull { it.id == id && it.address != null } ?: return AppModel.AccountRemove.NotFound
        val groupId = e.groupId ?: return AppModel.AccountRemove.NotRemovable
        val index = e.accountIndex ?: return AppModel.AccountRemove.NotRemovable
        if (e.hidden || WalletSheet.order(list).count { it.groupId == groupId } <= 1) return AppModel.AccountRemove.NotRemovable
        if (id !in accounts.groups.removableIds()) return AppModel.AccountRemove.NotRemovable
        val wasActive = accounts._wallet.value?.id == id
        val next = if (wasActive) WalletSheet.switchTarget(list, id, ActiveWallet.previous(prefs)) ?: return AppModel.AccountRemove.NotRemovable else null
        onRemoving(groupId)
        accounts.markRemoved(listOf(id))
        if (next != null) {
            sends.endSend()
            withContext(Dispatchers.Main) { setActive(next, null) }
        }
        val done = withContext(Dispatchers.IO) {
            runCatching {
                liveSync.engineOrNull?.let { liveSync.syncWallets() }
                removeHook?.invoke("engine-dropped")
                liveSync.engineOrNull?.awaitIdle()
                accounts.groups.removeUnused(id)
            }.getOrDefault(false)
        }
        if (!done) {
            withContext(Dispatchers.IO) {
                accounts.unmarkRemoved(id)
                runCatching { accounts.publishList(accounts.wallets.list()) }
                runCatching { liveSync.engineOrNull?.let { liveSync.syncWallets() } }
            }
            if (wasActive) accounts._walletList.value.firstOrNull { it.id == id }?.let { back -> withContext(Dispatchers.Main) { setActive(back, null) } }
            return AppModel.AccountRemove.NotRemovable
        }
        withContext(Dispatchers.IO) {
            try {
                accounts.groups.markScanned(groupId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("FlickImport", "remove: owed import scan not cleared (${e.javaClass.simpleName})")
            }
            hist.dropBackfill(id)
            homeState.forgetHome(id)
            rows.forget(id)
            checked.forget(id)
            liveSync.forget(id)
            homeState.forgetSnapshot(id)
            runCatching { notifier.clearWallet(id) }
            removeHook?.invoke("rows-removed")
            accounts.dropRepo(id)
            runCatching { accounts.snapshotFor(id).delete() }
            accounts.regroup()
            accounts.publishList(accounts.wallets.list())
        }
        AppModel.AccountRemove.Removed(AppModel.RemovedAccount(id, groupId, index, e.name, e.position, wasActive))
    }

    suspend fun removeWalletGroup(groupId: Long): AppModel.RemoveResult {
        val members = accounts.walletAccounts(groupId).ifEmpty { return AppModel.RemoveResult.Blocked }
        val ids = members.map { it.id }.toSet()
        val activeGone = accounts._wallet.value?.id.let { it == null || it in ids }
        val name = accounts.groups.groups().firstOrNull { it.id == groupId }?.name ?: members.first().name
        val rest = accounts._walletList.value.filter { it.id !in ids && it.address != null }
        if (rest.isEmpty()) {
            val recovered = accounts.wallets.recoveredIds()
            if (accounts.wallets.all().any { it.id !in ids && (it.address != null || it.id in recovered) }) return AppModel.RemoveResult.Blocked
            removeWallet()
            return AppModel.RemoveResult.Wiped
        }
        accounts.markRemoved(ids)
        if (activeGone) {
            val prev = ActiveWallet.previous(prefs)
            val shown = WalletSheet.order(rest)
            val next = shown.firstOrNull { it.id == prev } ?: shown.firstOrNull() ?: rest.first()
            sends.endSend()
            withContext(Dispatchers.Main) { setActive(next, null) }
        }
        withContext(Dispatchers.IO) {
            liveSync.engineOrNull?.let { liveSync.syncWallets() }
            removeHook?.invoke("engine-dropped")
            liveSync.engineOrNull?.awaitIdle()
            for (id in ids) {
                hist.dropBackfill(id)
                homeState.forgetHome(id)
                rows.forget(id)
                checked.forget(id)
                liveSync.forget(id)
                homeState.forgetSnapshot(id)
                val gone = runCatching { accounts.groups.detachAccount(id) }.getOrDefault(emptyList())
                gone.forEach { vid -> runCatching { accounts.vaultById(vid).destroy() } }
                accounts.wallets.removeRows(id)
                runCatching { notifier.clearWallet(id) }
                accounts.dropRepo(id)
                accounts.snapshotFor(id).delete()
            }
            removeHook?.invoke("rows-removed")
            accounts.regroup()
            accounts.publishList(accounts.wallets.list())
        }
        removedName.value = name
        return AppModel.RemoveResult.Removed(name)
    }

    suspend fun removeWallet() = withContext(Dispatchers.IO) {
        sends.endSend()
        val gone = accounts._walletList.value.map { it.id } + 1L
        accounts.addRemovedIds(gone)
        runCatching { notifier.clearAll() }
        accounts.markReposRemoved()
        accounts.publishList(emptyList())
        chainsOf().wipe()
        liveSync.liveStarted = false
        PendingJobs.cancel(app)
        runCatching { SyncJobs.cancel(app) }
        HistoryJobs.cancel(app)
        hist.stopForWipe()
        accounts._walletList.value.forEach { e -> runCatching { accounts.vaultFor(e.id).destroy() } }
        accounts.vaultFor(1).destroy()
        runCatching { KeyVault.destroyAll(accounts.noBackupDir) }
        runCatching { accounts.wipeKeys() }
        runCatching { endpoints.resetAll() }
        runCatching { btcw.wipeOwn() }
        hist.awaitStep()
        clearLastRemoved()
        store.wipe()
        gone.forEach { accounts.snapshotFor(it).delete() }
        accounts.clearAfterWipe()
        homeState.clearHomes()
        rows.clear()
        gone.forEach { checked.forget(it); liveSync.forget(it) }
        homeState.clearSnapshots()
        ActiveWallet.write(prefs, 1, null)
        accounts._wallet.value = null
    }
}
