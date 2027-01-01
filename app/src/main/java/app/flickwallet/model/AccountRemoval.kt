package app.flickwallet.model

import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.flickwallet.FlickApp
import app.flickwallet.core.security.KeyVault
import app.flickwallet.core.security.SecretWipe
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

    val removed = MutableStateFlow<Removed?>(null)
    private val removedSeq = java.util.concurrent.atomic.AtomicLong()

    data class Removed(val name: String, val seq: Long)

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
        val w = accounts._wallet.value ?: run {
            val others = othersKnown { accounts.otherPhrasesStored(except = 0L) } ?: return AppModel.RemoveResult.NotRemoved
            return if (others) AppModel.RemoveResult.OtherWalletPending else AppModel.RemoveResult.AlreadyGone
        }
        val rest = accounts._walletList.value.filter { it.id != w.id && it.saved }
        if (rest.isEmpty()) {
            val others = othersKnown { accounts.otherPhrasesStored(except = w.id) } ?: return AppModel.RemoveResult.NotRemoved
            if (others) return AppModel.RemoveResult.OtherWalletPending
            return removeWallet()
        }
        val prev = ActiveWallet.previous(prefs)
        val next = rest.firstOrNull { it.id == prev } ?: rest.first()
        val records = recordVaults(listOf(w.id)) ?: return AppModel.RemoveResult.NotRemoved
        val before = accounts._walletList.value
        val shown = AccountNames.Names(before, accounts.walletGroups.value).of(w.id) ?: w.name
        accounts.markRemoved(listOf(w.id))
        sends.endSend()
        withContext(Dispatchers.Main) { setActive(next, null) }
        withContext(Dispatchers.IO) {
            liveSync.engineOrNull?.let { e -> liveSync.syncWallets() }
            removeHook?.invoke("engine-dropped")
            removeHook?.invoke("awaiting-batches")
            liveSync.engineOrNull?.awaitIdle()
            if (!detachAndRemove(w.id)) {
                settle(records)
                giveBack(listOf(w.id), w.id, before)
                return@withContext false
            }
            settle(records)
            hist.dropBackfill(w.id)
            homeState.forgetHome(w.id)
            rows.forget(w.id)
            checked.forget(w.id)
            liveSync.forget(w.id)
            homeState.forgetSnapshot(w.id)
            accounts.regroup()
            runCatching { notifier.clearWallet(w.id) }
            removeHook?.invoke("rows-removed")
            accounts.dropRepo(w.id)
            accounts.deleteSnapshot(w.id)
            accounts.reloadList()
            true
        }.let { removed -> if (!removed) return AppModel.RemoveResult.NotRemoved }
        removed.value = Removed(shown, removedSeq.incrementAndGet())
        return AppModel.RemoveResult.Removed(shown)
    }

    private val removeOne = kotlinx.coroutines.sync.Mutex()

    suspend fun removeAccount(id: Long): AppModel.AccountRemove = removeOne.withLock {
        val list = accounts._walletList.value
        val e = list.firstOrNull { it.id == id && it.saved } ?: return AppModel.AccountRemove.NotFound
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
                runCatching { accounts.reloadList() }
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
            runCatching { accounts.deleteSnapshot(id) }
            accounts.regroup()
            accounts.reloadList()
        }
        AppModel.AccountRemove.Removed(AppModel.RemovedAccount(id, groupId, index, e.name, e.position, wasActive, e.nameN, e.nameAuto))
    }

    suspend fun removeWalletGroup(groupId: Long): AppModel.RemoveResult {
        val members = accounts.walletAccounts(groupId).ifEmpty { return AppModel.RemoveResult.AlreadyGone }
        val ids = members.map { it.id }.toSet()
        val activeBefore = accounts._wallet.value?.id
        val activeGone = activeBefore.let { it == null || it in ids }
        val name = accounts.groups.groups().firstOrNull { it.id == groupId }?.let { GeneratedNames.of(it).name } ?: members.first().name
        val rest = accounts._walletList.value.filter { it.id !in ids && it.saved }
        if (rest.isEmpty()) {
            val others = othersKnown {
                val recovered = accounts.wallets.recoveredIds()
                accounts.wallets.all().any { it.id !in ids && (it.saved || it.id in recovered) }
            } ?: return AppModel.RemoveResult.NotRemoved
            if (others) return AppModel.RemoveResult.OtherWalletPending
            return removeWallet()
        }
        val records = recordVaults(ids) ?: return AppModel.RemoveResult.NotRemoved
        val before = accounts._walletList.value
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
            val done = ArrayList<Long>()
            for (id in ids) {
                if (!detachAndRemove(id)) break
                done += id
                hist.dropBackfill(id)
                homeState.forgetHome(id)
                rows.forget(id)
                checked.forget(id)
                liveSync.forget(id)
                homeState.forgetSnapshot(id)
                runCatching { notifier.clearWallet(id) }
                accounts.dropRepo(id)
                accounts.deleteSnapshot(id)
            }
            settle(records)
            if (done.size < ids.size) {
                runCatching { accounts.regroup() }
                giveBack(ids - done.toSet(), activeBefore.takeIf { activeGone }, before)
                return@withContext false
            }
            removeHook?.invoke("rows-removed")
            accounts.regroup()
            accounts.reloadList()
            true
        }.let { removed -> if (!removed) return AppModel.RemoveResult.NotRemoved }
        removed.value = Removed(name, removedSeq.incrementAndGet())
        return AppModel.RemoveResult.Removed(name)
    }

    suspend fun removeWallet(): AppModel.RemoveResult = wipeEverything(ownServers = true)

    internal suspend fun wipeEverything(
        ownServers: Boolean,
        wipeOverride: SecretWipe? = null,
    ): AppModel.RemoveResult = withContext(Dispatchers.IO) {
        val wipe = wipeOverride ?: accounts.wipe
        val token = java.util.UUID.randomUUID().toString()
        val entry = try {
            accounts.groups.setWipeToken(token)
            wipe.record(SecretWipe.Owner.Store(token), wipe.everything(ownServers))
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (e: Exception) {
            android.util.Log.w("FlickWipe", "wipe: token not written (${e.javaClass.simpleName})")
            null
        } ?: return@withContext AppModel.RemoveResult.NotRemoved
        try {
            val list = accounts._walletList.value
            val active = accounts._wallet.value
            sends.endSend()
            val gone = list.map { it.id } + 1L
            accounts.addRemovedIds(gone)
            runCatching { notifier.clearAll() }
            accounts.markReposRemoved()
            val wipeHold = accounts.publishWiped()
            var held = true
            suspend fun rollBack() {
                gone.forEach(accounts::unmarkRemoved)
                if (held) accounts.wipeRolledBack(wipeHold)
                held = false
            }
            val committed = try {
                chainsOf().wipe()
                liveSync.liveStarted = false
                PendingJobs.cancel(app)
                runCatching { SyncJobs.cancel(app) }
                HistoryJobs.cancel(app)
                hist.stopForWipe()
                hist.awaitStep()
                store.wipe()
                accounts.groups.wipeToken() != token
            } catch (c: kotlinx.coroutines.CancellationException) {
                rollBack()
                throw c
            } catch (e: Exception) {
                android.util.Log.w("FlickWipe", "wipe: database not deleted (${e.javaClass.simpleName})")
                false
            }
            if (!committed) {
                rollBack()
                runCatching { accounts.reloadList() }
                val back = active?.let { a -> accounts._walletList.value.firstOrNull { it.id == a.id } } ?: accounts._walletList.value.firstOrNull()
                if (back != null) withContext(Dispatchers.Main) { setActive(back, null) }
                runCatching { SyncJobs.ensureScheduled(app) }
                withContext(Dispatchers.Main) { liveSync.startLive() }
                return@withContext AppModel.RemoveResult.NotRemoved
            }
            accounts.clearAfterWipe(store.generation)
            held = false
            wipe.finish(wipe.markCommitted(entry), aliasesToo = true)
            runCatching { accounts.wipeKeys() }
            if (ownServers) {
                runCatching { endpoints.resetAll() }
                runCatching { btcw.wipeOwn() }
            }
            clearLastRemoved()
            gone.forEach { accounts.deleteSnapshot(it) }
            homeState.clearHomes()
            rows.clear()
            gone.forEach { checked.forget(it); liveSync.forget(it) }
            homeState.clearSnapshots()
            ActiveWallet.write(prefs, 1, null)
            accounts._wallet.value = null
            AppModel.RemoveResult.Wiped
        } finally {
            wipe.release(entry)
        }
    }

    private suspend fun othersKnown(read: suspend () -> Boolean): Boolean? = try {
        withContext(Dispatchers.IO) { read() }
    } catch (c: kotlinx.coroutines.CancellationException) {
        throw c
    } catch (e: Exception) {
        android.util.Log.w("FlickWipe", "remove: stored phrases not read (${e.javaClass.simpleName})")
        null
    }

    private suspend fun recordVaults(accountIds: Collection<Long>): List<SecretWipe.Entry>? = withContext(Dispatchers.IO) {
        val wipe = accounts.wipe
        val out = ArrayList<SecretWipe.Entry>()
        try {
            val all = accounts.wallets.all()
            val vaults = LinkedHashMap<Long, Long>()
            for (id in accountIds) {
                val group = all.firstOrNull { it.id == id }?.groupId
                val ids = if (group == null) listOf(id) else accounts.groups.vaultIds(group).ifEmpty { listOf(id) }
                ids.forEach { vaults[it] = id }
            }
            for ((v, account) in vaults) out += wipe.record(SecretWipe.Owner.Vault(v, account), wipe.seedItems(v)) ?: throw java.io.IOException("record")
            out
        } catch (c: kotlinx.coroutines.CancellationException) {
            out.forEach(wipe::drop)
            throw c
        } catch (e: Exception) {
            android.util.Log.w("FlickWipe", "remove: not recorded (${e.javaClass.simpleName})")
            out.forEach(wipe::drop)
            null
        }
    }

    suspend fun forgetReplaced(id: Long) = withContext(Dispatchers.IO) {
        accounts.markRemoved(listOf(id))
        hist.dropBackfill(id)
        homeState.forgetHome(id)
        rows.forget(id)
        checked.forget(id)
        liveSync.forget(id)
        homeState.forgetSnapshot(id)
        runCatching { notifier.clearWallet(id) }
        accounts.dropRepo(id)
        accounts.deleteSnapshot(id)
        try {
            accounts.wallets.removeRows(id)
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (e: Exception) {
            android.util.Log.w("FlickImport", "replace: leftover rows not removed (${e.javaClass.simpleName})")
        }
    }

    private suspend fun detachAndRemove(id: Long): Boolean = try {
        accounts.groups.detachAndRemove(id)
        true
    } catch (c: kotlinx.coroutines.CancellationException) {
        throw c
    } catch (e: Exception) {
        android.util.Log.w("FlickWipe", "remove: rows not removed (${e.javaClass.simpleName})")
        false
    }

    private suspend fun settle(records: List<SecretWipe.Entry>) {
        val wipe = accounts.wipe
        for (e in records) {
            val o = e.owner as SecretWipe.Owner.Vault
            try {
                if (accounts.groups.rowsGone(listOf(o.vaultId, o.accountId), listOf(o.vaultId))) wipe.finish(wipe.markCommitted(e), aliasesToo = true) else wipe.drop(e)
            } catch (c: kotlinx.coroutines.CancellationException) {
                wipe.release(e)
                throw c
            } catch (x: Exception) {
                android.util.Log.w("FlickWipe", "remove: commit not checked (${x.javaClass.simpleName})")
                wipe.release(e)
            }
        }
    }

    private suspend fun giveBack(ids: Collection<Long>, activeId: Long?, before: List<WalletEntry>) {
        ids.forEach(accounts::unmarkRemoved)
        runCatching { accounts.reloadList() }.onFailure { accounts.publishList(before) }
        runCatching { liveSync.engineOrNull?.let { liveSync.syncWallets() } }
        val back = activeId?.let { a -> accounts._walletList.value.firstOrNull { it.id == a } }
        if (back != null) withContext(Dispatchers.Main) { setActive(back, null) }
    }
}
