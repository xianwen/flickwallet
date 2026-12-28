package app.flickwallet.model

import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.flickwallet.FlickApp
import app.flickwallet.core.FlickCore
import app.flickwallet.core.Network
import app.flickwallet.core.WalletSecret
import app.flickwallet.core.security.KeyVault
import app.flickwallet.data.snapshot.SnapshotFile
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.WalletRepository
import app.flickwallet.data.store.WalletRules

import app.flickwallet.data.store.Counterparty
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletGroup
import app.flickwallet.data.store.WalletGroups
import app.flickwallet.data.store.Wallets
import app.flickwallet.notify.TxNotifier
private const val RECOVER_SCAN = 256

internal class AccountSession(
    private val app: FlickApp,
    private val scope: CoroutineScope,
    private val prefsOf: () -> SharedPreferences,
    private val storeOf: () -> Store,
    private val coreNetwork: Network,
    private val notifierOf: () -> TxNotifier,
) {
    private val prefs: SharedPreferences get() = prefsOf()
    private val store: Store get() = storeOf()
    private val notifier: TxNotifier get() = notifierOf()

    val wallets: Wallets by lazy { Wallets(store) }
    internal val repos = java.util.concurrent.ConcurrentHashMap<Long, WalletRepository>()

    fun repoFor(id: Long, address: String? = null): WalletRepository {
        if (id in removedIds) return WalletRepository(store, id).also { r -> r.removed = true; if (address != null) r.address = address }
        val r = repos.getOrPut(id) { WalletRepository(store, id) }
        if (address == null || r.address == address) return r
        if (r.address.isEmpty()) return r.also { it.address = address }
        return WalletRepository(store, id).also { it.address = address; repos[id] = it }
    }

    internal val removedIds: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    val repo: WalletRepository get() = repoFor(activeId)

    fun activeRows(): ActiveWalletRows {
        val loaded = _wallet.value
        if (loaded != null) {
            val current = repoFor(loaded.id)
            return ActiveWalletRows { current }
        }
        val pending = scope.async(Dispatchers.IO) { repo }
        return ActiveWalletRows { pending.await() }
    }

    private val deviceSecure = { app.getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure }

    fun deviceSecureNow(): Boolean = deviceSecure()

    fun vaultFor(id: Long): KeyVault = vaultById(vaultIds[id] ?: id)

    @Volatile internal var wipeKeys: () -> Unit = {}

    fun vaultById(vaultId: Long): KeyVault = DebugEndpoints.vault(noBackupDir, vaultId) ?: KeyVault(noBackupDir, deviceSecure, vaultId)

    val groups: WalletGroups by lazy { WalletGroups(store) }

    @Volatile internal var vaultIds: Map<Long, Long> = emptyMap()

    internal val groupNames = java.util.concurrent.ConcurrentHashMap<Long, String>()

    internal suspend fun regroup() = withContext(Dispatchers.IO) {
        runCatching { groups.ensureGroups(hasVaultFile = { KeyVault.exists(noBackupDir, it) }, names = groupNames.toMap()) }
        runCatching { vaultIds = groups.vaultMap() }
    }

    internal val noBackupDir: java.io.File by lazy { app.noBackupFilesDir }

    val vault: KeyVault get() = vaultFor(activeId)
    internal fun snapshotFor(id: Long) = SnapshotFile(noBackupDir, id)

    val activeId: Long get() = _wallet.value?.id ?: ActiveWallet.read(prefs)

    internal val _wallet = MutableStateFlow<WalletInfo?>(null)
    val wallet: StateFlow<WalletInfo?> = _wallet

    internal val _walletList = MutableStateFlow<List<WalletEntry>>(emptyList())
    val walletList: StateFlow<List<WalletEntry>> = _walletList

    private val listLock = Any()

    private var listAt = -1L

    internal fun publishList(rows: List<WalletEntry>, at: Long? = null) = synchronized(listLock) {
        if (at != null) {
            if (at < listAt) return@synchronized
            listAt = at
        }
        _walletList.value = if (removedIds.isEmpty()) rows else rows.filter { it.id !in removedIds }
    }

    internal fun markRemoved(ids: Collection<Long>) = synchronized(listLock) {
        removedIds += ids
        _walletList.value = _walletList.value.filter { it.id !in removedIds }
        ids.forEach { repos[it]?.removed = true }
    }

    internal fun unmarkRemoved(id: Long) = synchronized(listLock) {
        removedIds -= id
        repos.remove(id)
    }

    suspend fun loadList() {
        runCatching { recoverWallets() }
        dropHalfSaved()
        regroup()
        val list = wallets.list()
        publishList(list)
        val saved = ActiveWallet.read(prefs)
        val entry = list.firstOrNull { it.id == saved } ?: list.firstOrNull()
        _wallet.value = entry?.let(::infoOf)
        if (entry != null && entry.id != saved) ActiveWallet.write(prefs, entry.id, null)
    }

    internal fun infoOf(e: WalletEntry) =
        WalletInfo(e.accountIndex ?: 0, e.address!!, e.id, e.name, e.phraseId).also { repoFor(e.id, e.address) }

    private var listWatch: Job? = null

    internal fun watchWalletList() {
        if (listWatch?.isActive == true) return
        listWatch = scope.launch {
            wallets.observeAt().collect { (at, list) ->
                if (list.any { it.groupId == null } || list.any { it.id !in vaultIds }) regroup()
                publishList(list, at)
                val w = _wallet.value ?: return@collect
                list.firstOrNull { it.id == w.id }?.let { e -> if (e.name != w.name || e.phraseId != w.phraseId) _wallet.value = infoOf(e) }
            }
        }
    }

    private suspend fun dropHalfSaved() {
        val all = runCatching { wallets.all() }.getOrDefault(emptyList())
        if (all.none { it.address != null }) return
        val recovered = runCatching { wallets.recoveredIds() }.getOrElse { return }
        all.filter { it.address == null && it.id !in recovered }.forEach { e ->
            runCatching { vaultFor(e.id).destroy() }
            runCatching { wallets.removeRows(e.id) }
        }
    }

    private val recoverLock = kotlinx.coroutines.sync.Mutex()

    internal suspend fun recoverWallets(): List<Long> = withContext(Dispatchers.IO) {
        recoverLock.withLock {
            if (wallets.all().isNotEmpty() && wallets.pendingRecovery().isEmpty() && wallets.recoveredIds().isEmpty()) {
                if (!prefs.getBoolean(AppModel.VAULT_ROWS_CHECKED, false)) prefs.edit().putBoolean(AppModel.VAULT_ROWS_CHECKED, true).apply()
                return@withLock emptyList()
            }
            val ids = KeyVault.storedIds(noBackupDir)
            val snaps = ids.mapNotNull { id -> snapshotFor(id).read()?.let { s -> id to (s.name to s.address) } }.toMap()
            val added = wallets.recoverFromVaults(ids, snaps)
            if (added.isNotEmpty()) for (chain in ChainReady.KEYS.keys) ChainReady.set(prefs, chain, false)
            if (!prefs.getBoolean(AppModel.VAULT_ROWS_CHECKED, false) && wallets.pendingRecovery().isEmpty()) prefs.edit().putBoolean(AppModel.VAULT_ROWS_CHECKED, true).apply()
            added
        }
    }

    internal suspend fun provenIndex(e: WalletEntry, secret: WalletSecret): Int? {
        if (e.accountIndex != null || e.id !in wallets.recoveredIds()) return null
        val derived = FlickCore.deriveAccounts(secret, coreNetwork, (0 until RECOVER_SCAN).toList()).map { it.address }
        val phraseId = derived[0]
        val index = e.address?.let { a -> derived.indexOfFirst { it.equals(a, ignoreCase = true) } }?.takeIf { it >= 0 }
            ?: WalletRules.nextAccountIndex(
                wallets.all().filter { it.id != e.id && it.phraseId.equals(phraseId, ignoreCase = true) }.mapNotNull { it.accountIndex }.toSet(),
                wallets.funded(phraseId),
            )
        val address = if (index < derived.size) derived[index] else FlickCore.deriveAccounts(secret, coreNetwork, listOf(index)).single().address
        wallets.restoreRecovered(e.id, address, index, phraseId)
        return index
    }

    internal suspend fun newWalletId(): Long = withContext(Dispatchers.IO) {
        if (KeyVault.storedIds(noBackupDir).isEmpty() && wallets.all().isEmpty()) return@withContext 1L.also { wallets.claimFirst() }
        var id = wallets.nextId()
        while (KeyVault.exists(noBackupDir, id)) id = wallets.nextId()
        id
    }

    internal suspend fun otherPhrasesStored(except: Long) = withContext(Dispatchers.IO) {
        val recovered = wallets.recoveredIds()
        wallets.all().any { it.id != except && (it.address != null || it.id in recovered) }
    }

    internal fun addressOf(id: Long): String? =
        _walletList.value.firstOrNull { it.id == id }?.address ?: _wallet.value?.takeIf { it.id == id }?.address

    suspend fun allCounterparties(): List<Counterparty> =
        _walletList.value.filter { it.address != null }.flatMap { e -> repoFor(e.id, e.address).counterparties() }
            .groupBy { it.address.lowercase() }.values.map { same ->
                Counterparty(
                    address = same.firstOrNull { it.address != it.address.lowercase() }?.address ?: same.first().address,
                    sentTo = same.any { it.sentTo },
                    lastAt = same.maxOf { it.lastAt },
                )
            }.sortedByDescending { it.lastAt }

    val walletGroups: kotlinx.coroutines.flow.Flow<List<WalletGroup>> get() = groups.observe()

    val pooledCounts: kotlinx.coroutines.flow.Flow<Map<Long, Int>> get() = groups.observePooled()

    suspend fun hideAccount(id: Long): AppModel.HideOutcome = withContext(Dispatchers.IO) {
        if (id == activeId) return@withContext AppModel.HideOutcome.ACTIVE
        val e = _walletList.value.firstOrNull { it.id == id } ?: return@withContext AppModel.HideOutcome.NOT_FOUND
        val address = e.address
        if (address != null && hasSendInProgress(id, address)) return@withContext AppModel.HideOutcome.SEND_IN_FLIGHT
        when (groups.hide(id)) {
            WalletGroups.HideResult.Ok -> AppModel.HideOutcome.HIDDEN.also {
                wallets.listAt().let { (at, list) -> publishList(list, at) }
                runCatching { notifier.clearWallet(id) }
            }
            WalletGroups.HideResult.LastShown -> AppModel.HideOutcome.LAST_SHOWN
            WalletGroups.HideResult.SendInFlight -> AppModel.HideOutcome.SEND_IN_FLIGHT
            WalletGroups.HideResult.NotFound -> AppModel.HideOutcome.NOT_FOUND
        }
    }

    suspend fun renameAccount(id: Long, name: String): WalletRules.NameCheck = withContext(Dispatchers.IO) {
        groups.renameAccount(id, name).also { if (it == WalletRules.NameCheck.Ok && id == _wallet.value?.id) _wallet.value = _wallet.value?.copy(name = name.trim()) }
    }

    suspend fun renameWallet(groupId: Long, name: String): WalletRules.NameCheck = withContext(Dispatchers.IO) { groups.renameGroup(groupId, name) }

    suspend fun reorderWallets(ids: List<Long>): Boolean = withContext(Dispatchers.IO) { groups.reorderGroups(ids) }

    fun keysMatch(id: Long): Boolean = _walletList.value.firstOrNull { it.id == id }?.keyMismatch != true

    suspend fun rename(name: String): WalletRules.NameCheck {
        val w = _wallet.value ?: return WalletRules.NameCheck.Empty
        val check = WalletRules.checkName(name, _walletList.value.filter { it.id != w.id }.map { it.name })
        if (check == WalletRules.NameCheck.Ok) {
            withContext(Dispatchers.IO) { wallets.rename(w.id, name.trim()) }
            _wallet.value = w.copy(name = name.trim())
        }
        return check
    }

    suspend fun hasSendInProgress(id: Long, address: String): Boolean = groups.sendInFlight(id) || repoFor(id, address).let { r ->
        r.watched().any { it.status.inFlight } || r.rejectedWatch().isNotEmpty() || r.supersededWatch().isNotEmpty()
    }

    fun activeWalletAccounts(): List<WalletEntry> {
        val e = _walletList.value.firstOrNull { it.id == _wallet.value?.id } ?: return emptyList()
        val g = e.groupId ?: return listOf(e)
        return walletAccounts(g)
    }

    fun walletAccounts(groupId: Long): List<WalletEntry> =
        WalletSheet.order(_walletList.value.filter { it.groupId == groupId }, keep = null).let { shown ->
            shown + _walletList.value.filter { it.groupId == groupId && it.hidden && it.address != null && it !in shown }
        }

    fun dropRepo(id: Long) {
        repos.remove(id)
    }

    fun addRemovedIds(ids: Collection<Long>) {
        removedIds += ids
    }

    fun markReposRemoved() {
        repos.values.forEach { it.removed = true }
    }

    fun clearAfterWipe() {
        repos.clear()
        removedIds.clear()
    }
}
