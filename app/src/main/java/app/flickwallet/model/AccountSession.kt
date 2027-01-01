package app.flickwallet.model

import app.flickwallet.core.security.KeystoreAliases
import app.flickwallet.core.security.SecretWipe
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.flickwallet.FlickApp
import app.flickwallet.core.FlickCore
import app.flickwallet.core.Network
import app.flickwallet.core.ChainKind
import app.flickwallet.core.WalletSecret
import app.flickwallet.core.security.KeyVault
import app.flickwallet.data.snapshot.SnapshotFile
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.WalletRepository
import app.flickwallet.data.store.WalletRules

import app.flickwallet.data.store.Counterparty
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.snapshot.UiSnapshot
import app.flickwallet.data.store.WalletGroup
import app.flickwallet.data.store.WalletGroups
import app.flickwallet.data.store.WalletRows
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

    internal val groupNames = java.util.concurrent.ConcurrentHashMap<Long, Int>()

    internal val groupTexts = java.util.concurrent.ConcurrentHashMap<Long, String>()

    internal suspend fun regroup() = withContext(Dispatchers.IO) {
        runCatching { groups.ensureGroups(hasVaultFile = { KeyVault.exists(noBackupDir, it) }, numbers = groupNames.toMap(), texts = groupTexts.toMap()) }
        runCatching { vaultIds = groups.vaultMap() }
    }

    internal val noBackupDir: java.io.File by lazy { app.noBackupFilesDir }

    internal suspend fun retryWipes() = withContext(Dispatchers.IO) {
        try {
            for (e in wipe.pending().entries) {
                try {
                    val done = when {
                        e.committed -> e
                        wipeCommitted(e.owner) -> wipe.markCommitted(e)
                        else -> null
                    }
                    if (done != null) wipe.finish(done, aliasesToo = true) else wipe.drop(e)
                } catch (c: kotlinx.coroutines.CancellationException) {
                    throw c
                } catch (x: Exception) {
                    android.util.Log.w("FlickWipe", "start: record not settled (${x.javaClass.simpleName})")
                }
            }
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (x: Exception) {
            android.util.Log.w("FlickWipe", "start: records not read (${x.javaClass.simpleName})")
        }
    }

    private suspend fun wipeCommitted(owner: SecretWipe.Owner): Boolean = when (owner) {
        is SecretWipe.Owner.Vault -> groups.rowsGone(listOf(owner.vaultId, owner.accountId), listOf(owner.vaultId))
        is SecretWipe.Owner.Wallet -> groups.rowsGone(listOf(owner.id), listOf(owner.id))
        is SecretWipe.Owner.Store -> groups.wipeToken() != owner.token
    }

    internal val wipe: SecretWipe by lazy {
        SecretWipe(noBackupDir, KeystoreAliases(), log = { android.util.Log.w("FlickWipe", it) })
    }

    val vault: KeyVault get() = vaultFor(activeId)
    internal fun snapshotFor(id: Long) = SnapshotFile(noBackupDir, id)

    val activeId: Long get() = _wallet.value?.id ?: ActiveWallet.read(prefs)

    internal val _wallet = MutableStateFlow<WalletInfo?>(null)
    val wallet: StateFlow<WalletInfo?> = _wallet

    internal val _walletList = MutableStateFlow<List<WalletEntry>>(emptyList())
    val walletList: StateFlow<List<WalletEntry>> = _walletList

    private val _walletGroups = MutableStateFlow<List<WalletGroup>>(emptyList())
    val walletGroups: StateFlow<List<WalletGroup>> = _walletGroups

    private val listLock = Any()

    private var listAt = -1L

    internal fun publishList(rows: List<WalletEntry>, at: Long? = null, groups: List<WalletGroup>? = null) = synchronized(listLock) {
        if (at != null) {
            if (at < listAt) return@synchronized
            listAt = at
        }
        if (groups != null) _walletGroups.value = groups
        _walletList.value = if (removedIds.isEmpty()) rows else rows.filter { it.id !in removedIds }
    }

    private var lastRead: WalletRows? = null

    private var gen = 0L

    private val _shownGen = MutableStateFlow(0L)

    internal val shownGen: StateFlow<Long> = _shownGen

    private var hold: WipeHold? = null

    internal class WipeHold(val read: WalletRows?, val list: List<WalletEntry>, val groups: List<WalletGroup>)

    internal fun publish(rows: WalletRows): Boolean = synchronized(listLock) {
        if (hold != null || rows.gen < gen) return@synchronized false
        publishList(rows.list.map(GeneratedNames::of), rows.at, rows.groups.map(GeneratedNames::of))
        (listAt == rows.at).also { took -> if (took) { gen = rows.gen; _shownGen.value = gen; lastRead = rows } }
    }

    internal fun republish() {
        if (synchronized(listLock) { lastRead?.let { publish(it) } } != true) return
        _wallet.value?.let { w -> _walletList.value.firstOrNull { it.id == w.id }?.let { e -> if (e.name != w.name) _wallet.value = w.copy(name = e.name) } }
    }

    internal fun publishWiped(): WipeHold = synchronized(listLock) {
        WipeHold(lastRead, _walletList.value, _walletGroups.value).also {
            hold = it
            lastRead = null
            publishList(emptyList(), groups = emptyList())
        }
    }

    internal fun wipeRolledBack(h: WipeHold): Unit = synchronized(listLock) {
        hold = null
        val read = h.read
        if (read == null || !publish(read)) publishList(h.list, groups = h.groups)
    }

    internal suspend fun reloadList(): Boolean = publish(wallets.listAt())

    internal fun markRemoved(ids: Collection<Long>) = synchronized(listLock) {
        removedIds += ids
        _walletList.value = _walletList.value.filter { it.id !in removedIds }
        ids.forEach { repos[it]?.removed = true }
    }

    internal fun unmarkRemoved(id: Long) = synchronized(listLock) {
        removedIds -= id
        repos.remove(id)
    }

    private val _listUnavailable = MutableStateFlow(false)
    val listUnavailable: StateFlow<Boolean> = _listUnavailable

    @Volatile internal var listHook: (suspend (attempt: Int) -> Unit)? = null

    private val _listRetrying = MutableStateFlow(false)
    val listRetrying: StateFlow<Boolean> = _listRetrying

    private val loadLock = kotlinx.coroutines.sync.Mutex()

    enum class Load { OPENED, EMPTY, UNAVAILABLE }

    suspend fun loadList(): Load = loadLock.withLock {
        if (_listUnavailable.value) return@withLock Load.UNAVAILABLE
        recovered().exceptionOrNull()?.let { e ->
            recoveryPending = true
            unavailable(e)
            return@withLock Load.UNAVAILABLE
        }
        val rows = readList(tries = 2) ?: return@withLock Load.UNAVAILABLE
        regroup()
        if (!openList(rows)) return@withLock Load.UNAVAILABLE
        dropHalfSaved()
        if (rows.list.isEmpty()) Load.EMPTY else Load.OPENED
    }

    fun claimRetry(): Boolean = _listUnavailable.value && _listRetrying.compareAndSet(false, true)

    fun releaseRetry() {
        _listRetrying.value = false
    }

    enum class Retry { OPENED, FAILED, NOT_NEEDED }

    suspend fun retryList(): Retry = loadLock.withLock {
        if (!_listUnavailable.value) return@withLock Retry.NOT_NEEDED
        if (recoveryPending && recovered().isFailure) return@withLock Retry.FAILED
        val rows = readList(tries = 1) ?: return@withLock Retry.FAILED
        regroup()
        if (!openList(rows)) return@withLock Retry.FAILED
        Retry.OPENED
    }

    suspend fun publishRecovered(open: suspend (WalletRows) -> Unit) = loadLock.withLock {
        if (_listUnavailable.value) return@withLock
        val rows = try {
            listHook?.invoke(1)
            wallets.listAt()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("FlickList", "wallet list: not read after the unlock (${e.javaClass.simpleName}); kept as shown")
            return@withLock
        }
        if (publish(rows)) open(rows)
    }

    internal suspend fun <T> readOrUnavailable(read: suspend () -> T): T? = try {
        read()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        unavailable(e)
        null
    }

    private suspend fun readList(tries: Int): WalletRows? {
        for (attempt in 1..tries) {
            try {
                listHook?.invoke(attempt)
                return wallets.listAt()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt == tries) unavailable(e)
            }
        }
        return null
    }

    private fun unavailable(e: Throwable) {
        if (_wallet.value != null) {
            android.util.Log.w("FlickList", "wallet list: not read again (${e.javaClass.simpleName}); kept as shown")
            return
        }
        android.util.Log.w("FlickList", "wallet list: not read (${e.javaClass.simpleName}); shown as unavailable")
        _listUnavailable.value = true
    }

    private fun openList(rows: WalletRows): Boolean {
        if (!publish(rows)) return false
        val list = rows.list
        val saved = ActiveWallet.read(prefs)
        val entry = list.firstOrNull { it.id == saved } ?: list.firstOrNull()
        if (entry == null) _wallet.value = null else if (activate(entry) == null) return false
        _listUnavailable.value = false
        if (entry != null && entry.id != saved) ActiveWallet.write(prefs, entry.id, null)
        return true
    }

    internal fun shown(e: WalletEntry): WalletEntry? = synchronized(listLock) {
        if (e.gen != gen) null else _walletList.value.firstOrNull { it.id == e.id && it.address == e.address }
    }

    internal fun activate(e: WalletEntry, before: (WalletEntry, WalletInfo) -> Unit = { _, _ -> }): WalletInfo? =
        whileShown(e) { cur ->
            infoOf(cur).also { info ->
                before(cur, info)
                _wallet.value = info
            }
        }

    internal fun <T : Any> whileShown(e: WalletEntry, block: (WalletEntry) -> T): T? = synchronized(listLock) {
        shown(e)?.let(block)
    }

    internal fun <T> ifShown(id: Long, gen: Long, block: () -> T): T? = synchronized(listLock) {
        if (gen == this.gen && _walletList.value.any { it.id == id }) block() else null
    }

    private val snapshotLock = Any()

    internal fun saveSnapshot(id: Long, gen: Long, snap: UiSnapshot): Boolean = synchronized(snapshotLock) {
        if (ifShown(id, gen) { true } != true) return@synchronized false
        snapshotFor(id).write(snap)
        true
    }.also { snapshotSaveDoneForTest?.invoke(id, gen, it) }

    @Volatile internal var snapshotSaveDoneForTest: ((id: Long, gen: Long, saved: Boolean) -> Unit)? = null

    internal fun deleteSnapshot(id: Long) = synchronized(snapshotLock) { snapshotFor(id).delete() }

    internal fun infoOf(e: WalletEntry) =
        WalletInfo(e.accountIndex ?: 0, e.address, e.id, GeneratedNames.of(e).name, e.groupAddress, e.gen, e.watch).also { repoFor(e.id, e.address) }

    private var listWatch: Job? = null

    private val watchLock = Any()

    internal val listWatching: Boolean get() = listWatch?.isActive == true

    internal fun watchWalletList(): Unit = synchronized(watchLock) {
        if (listWatch?.isActive == true) return
        listWatch = scope.launch {
            wallets.observeAt().catch { e ->
                if (e is kotlinx.coroutines.CancellationException || e !is Exception) throw e
                unavailable(e)
            }.collect { rows ->
                if (_listUnavailable.value) return@collect
                val list = rows.list
                if (list.any { it.groupId == null } || list.any { !it.watch && it.id !in vaultIds }) regroup()
                if (!publish(rows)) return@collect
                val w = _wallet.value ?: return@collect
                list.firstOrNull { it.id == w.id }?.let { e -> if (GeneratedNames.of(e).name != w.name || e.groupAddress != w.groupAddress) activate(e) }
            }
        }
    }

    private suspend fun dropHalfSaved() {
        try {
            val all = wallets.all()
            if (all.none { it.saved }) return
            val recovered = wallets.recoveredIds()
            dropHook?.invoke("snapshot")
            val marked = groups.importHalfIds()
            all.filter { !it.saved && it.id !in recovered && it.id !in marked }.forEach { e -> discardUnsaved(e.id, marked = false) }
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (x: Exception) {
            android.util.Log.w("FlickWipe", "half-saved rows not checked, none removed (${x.javaClass.simpleName})")
        }
    }

    @Volatile internal var dropHook: (suspend (String) -> Unit)? = null

    internal suspend fun discardUnsaved(id: Long, marked: Boolean, owned: () -> Boolean = { true }): Boolean {
        val vaults = setOf(vaultIds[id] ?: id, id)
        val entries = ArrayList<SecretWipe.Entry>()
        for (v in vaults) {
            val e = wipe.record(SecretWipe.Owner.Wallet(v), wipe.seedItems(v))
            if (e == null) {
                entries.forEach(wipe::drop)
                return false
            }
            entries += e
        }
        var removed = false
        try {
            if (groups.removeUnsaved(id, marked, owned) == null) return false
            removed = true
            for (e in entries) {
                val v = (e.owner as SecretWipe.Owner.Wallet).id
                if (groups.rowsGone(setOf(v, id), listOf(v))) wipe.finish(wipe.markCommitted(e), aliasesToo = true) else wipe.drop(e)
            }
            return true
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (x: Exception) {
            android.util.Log.w("FlickWipe", "unsaved wallet not removed (${x.javaClass.simpleName})")
            return false
        } finally {
            if (!removed) entries.forEach(wipe::drop) else entries.forEach(wipe::release)
        }
    }


    private val recoverLock = kotlinx.coroutines.sync.Mutex()

    internal suspend fun recoverWallets(): List<Long> {
        if (_listUnavailable.value) return emptyList()
        return recovered().getOrDefault(emptyList())
    }

    @Volatile private var recoveryPending = false

    private suspend fun recovered(): Result<List<Long>> = withContext(Dispatchers.IO) {
        recoverLock.withLock {
            try {
                recoverHook?.invoke()
                Result.success(recoverOnce()).also { recoveryPending = false }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("FlickRecover", "wallet recovery: not done (${e.javaClass.simpleName}); tried again at the next start, Try again or unlock")
                Result.failure(e)
            }
        }
    }

    @Volatile internal var recoverHook: (suspend () -> Unit)? = null

    private suspend fun recoverOnce(): List<Long> {
        if (wallets.all().isNotEmpty() && wallets.pendingRecovery().isEmpty() && wallets.recoveredIds().isEmpty()) {
            if (!prefs.getBoolean(AppModel.VAULT_ROWS_CHECKED, false)) prefs.edit { putBoolean(AppModel.VAULT_ROWS_CHECKED, true) }
            return emptyList()
        }
        val listed = KeyVault.storedIds(noBackupDir)
        val claimed = groups.importHalfIds()
        val ids = listed.filter { it !in claimed }
        val read = ids.mapNotNull { id -> snapshotFor(id).read()?.let { id to it } }.toMap()
        val snaps = read.mapValues { (_, s) -> s.name to s.address }
        val added = wallets.recoverFromVaults(ids, snaps, read.filterValues { it.nameN > 0 }.mapValues { (_, s) -> s.nameN })
        if (added.isNotEmpty()) for (chain in ChainReady.KEYS.keys) ChainReady.set(prefs, chain, false)
        if (!prefs.getBoolean(AppModel.VAULT_ROWS_CHECKED, false) && wallets.pendingRecovery().isEmpty()) prefs.edit { putBoolean(AppModel.VAULT_ROWS_CHECKED, true) }
        return added
    }

    internal suspend fun provenIndex(e: WalletEntry, secret: WalletSecret): Int? {
        if (e.accountIndex != null || e.id !in wallets.recoveredIds()) return null
        val derived = FlickCore.deriveAccounts(secret, coreNetwork, (0 until RECOVER_SCAN).toList()).map { it.address }
        val groupAddress = derived[0]
        val index = e.address?.let { a -> derived.indexOfFirst { it.equals(a, ignoreCase = true) } }?.takeIf { it >= 0 }
            ?: WalletRules.nextAccountIndex(
                wallets.all().filter { it.id != e.id && it.groupAddress.equals(groupAddress, ignoreCase = true) }.mapNotNull { it.accountIndex }.toSet(),
                wallets.funded(groupAddress),
            )
        val address = if (index < derived.size) derived[index] else FlickCore.deriveAccounts(secret, coreNetwork, listOf(index)).single().address
        wallets.restoreRecovered(e.id, address, index, groupAddress)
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
        wallets.all().any { it.id != except && (it.saved || it.id in recovered) }
    }

    internal fun addressOf(id: Long): String? =
        _walletList.value.firstOrNull { it.id == id }?.address ?: _wallet.value?.takeIf { it.id == id }?.address

    suspend fun allCounterparties(chain: ChainKind = ChainKind.ETH): List<Counterparty> =
        _walletList.value.filter { it.address != null }.flatMap { e -> repoFor(e.id, e.address).counterparties(chain) }
            .groupBy { it.address.lowercase() }.values.map { same ->
                Counterparty(
                    address = same.firstOrNull { it.address != it.address.lowercase() }?.address ?: same.first().address,
                    sentTo = same.any { it.sentTo },
                    lastAt = same.maxOf { it.lastAt },
                )
            }.sortedByDescending { it.lastAt }

    val pooledCounts: kotlinx.coroutines.flow.Flow<Map<Long, Int>> get() = groups.observePooled()

    suspend fun hideAccount(id: Long): AppModel.HideOutcome = withContext(Dispatchers.IO) {
        if (id == activeId) return@withContext AppModel.HideOutcome.ACTIVE
        val e = _walletList.value.firstOrNull { it.id == id } ?: return@withContext AppModel.HideOutcome.NOT_FOUND
        val address = e.address
        if (address != null && hasSendInProgress(id, address)) return@withContext AppModel.HideOutcome.SEND_IN_FLIGHT
        when (groups.hide(id)) {
            WalletGroups.HideResult.Ok -> AppModel.HideOutcome.HIDDEN.also {
                reloadList()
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

    suspend fun renameWallet(groupId: Long, name: String): WalletRules.NameCheck = withContext(Dispatchers.IO) {
        groups.renameGroup(groupId, name).also { reloadList() }
    }

    suspend fun reorderWallets(ids: List<Long>): Boolean = withContext(Dispatchers.IO) {
        groups.reorderGroups(ids).also { reloadList() }
    }

    fun keysMatch(id: Long): Boolean = _walletList.value.firstOrNull { it.id == id }?.keyMismatch != true

    suspend fun rename(name: String): WalletRules.NameCheck {
        val w = _wallet.value ?: return WalletRules.NameCheck.Empty
        val check = WalletRules.checkName(name, WalletRules.taken(WalletRules.NameKind.ACCOUNT, _walletList.value.filter { it.id != w.id }.map { it.stored }))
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
            shown + _walletList.value.filter { it.groupId == groupId && it.hidden && it.saved && it !in shown }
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

    fun clearAfterWipe(wiped: Long): Unit = synchronized(listLock) {
        hold = null
        gen = maxOf(gen, wiped)
        _shownGen.value = gen
        lastRead = null
        repos.clear()
        removedIds.clear()
    }
}
