package app.flickwallet.model

import app.flickwallet.R
import android.app.Activity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.flickwallet.core.CoreFailure
import app.flickwallet.core.FlickCore
import app.flickwallet.core.Network
import app.flickwallet.core.security.VaultException
import app.flickwallet.core.WalletSecret
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.WalletRules
import app.flickwallet.data.sync.SyncEngine

import app.flickwallet.core.security.KeyVault
import app.flickwallet.core.security.PinVault
import app.flickwallet.core.security.VaultKey
import app.flickwallet.data.btc.BtcScanState
import app.flickwallet.data.eth.ScannedAccount
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletRepository
internal class WalletOnboarding(
    private val accounts: AccountSession,
    private val auth: AuthGate,
    private val btcw: BtcWiring,
    private val keyFill: KeyFill,
    private val hist: HistoryCoordinator,
    private val syncOf: () -> SyncEngine,
    private val storeOf: () -> Store,
    private val coreNetwork: Network,
    private val endpointsOf: () -> Endpoints,
    private val clearLastRemoved: () -> Unit,
    private val activateNew: suspend (Long) -> Unit,
    private val online: () -> Boolean = { true },
    private val pool: AccountPool? = null,
    private val scanAccounts: suspend (List<String>) -> List<ScannedAccount> = { throw java.io.IOException("no account check") },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val activateImported: suspend (Long) -> Unit = activateNew,
) {

    private val sync: SyncEngine get() = syncOf()
    private val store: Store get() = storeOf()
    private val endpoints: Endpoints get() = endpointsOf()

    private val pending = PendingSecret()
    val pendingWords: List<String> get() = pending.words

    @Volatile
    private var pendingId: Long = 1

    fun clearPendingId() {
        pendingId = 0
    }

    @Volatile
    var pendingName: String = "Wallet 1"
        private set

    private suspend fun nextName(): String {
        val names = try {
            accounts.groups.groups().map { it.name } + accounts._walletList.value.filter { it.groupId == null }.map { it.name }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            accounts._walletList.value.map { it.name }
        }
        return WalletRules.nextWalletName(names)
    }

    val adding: Boolean get() = accounts._walletList.value.isNotEmpty()

    suspend fun createWallet(): List<String> = withContext(Dispatchers.Default) {
        discardPending()
        pendingName = nextName()
        val secret = FlickCore.createWallet(12)
        val words = try {
            val idx = FlickCore.wordIndices(secret)
            val list = FlickCore.wordlist
            val words = idx.map { list[it] }
            idx.fill(0)
            words
        } catch (t: Throwable) {
            secret.close()
            throw t
        }
        pending.set(secret, words)
        words
    }

    fun discardPending() {
        pending.discard()
        importGen.incrementAndGet()
        _importPlan.value = null
        savedHalfId = null
    }

    suspend fun importPhrase(phrase: String): AppModel.ImportResult = withContext(Dispatchers.Default) {
        discardPending()
        _importStep.value = null
        pendingName = nextName()
        try {
            pending.set(FlickCore.importPhrase(phrase))
            AppModel.ImportResult.Ok
        } catch (e: CoreFailure.UnknownWord) {
            AppModel.ImportResult.UnknownWord(e.position)
        } catch (_: CoreFailure.BadChecksum) {
            AppModel.ImportResult.BadChecksum
        } catch (e: CoreFailure.WrongWordCount) {
            AppModel.ImportResult.WrongCount(e.count)
        }
    }

    suspend fun duplicateOfPending(): WalletEntry? = withContext(Dispatchers.Default) {
        pending.use { secret, _ -> duplicateOf(secret) }
    }

    private fun duplicateOf(secret: WalletSecret): WalletEntry? {
        val id0 = FlickCore.deriveAccounts(secret, coreNetwork, listOf(0)).single().address
        return accounts._walletList.value.firstOrNull { e ->
            e.phraseId?.equals(id0, ignoreCase = true)
                ?: (e.accountIndex?.let { i -> FlickCore.deriveAccounts(secret, coreNetwork, listOf(i)).single().address.equals(e.address, ignoreCase = true) } == true)
        }
    }

    suspend fun checkPhrase(words: List<String>): AppModel.PhraseState = withContext(Dispatchers.Default) {
        val secret = try {
            FlickCore.importPhrase(words.joinToString(" "))
        } catch (_: CoreFailure) {
            return@withContext AppModel.PhraseState.Invalid
        }
        secret.use { s -> duplicateOf(s)?.let { AppModel.PhraseState.Duplicate(it) } ?: AppModel.PhraseState.Valid }
    }

    internal val holdsPendingPhrase: Boolean get() = pending.holds

    @Volatile private var pendingPin: ByteArray? = null

    @Volatile internal var saveHook: (suspend (String) -> Unit)? = null

    fun holdPin(pin: ByteArray) {
        dropPin()
        pendingPin = pin.copyOf()
    }

    fun dropPin() {
        pendingPin?.fill(0)
        pendingPin = null
    }

    private fun firstWallet(): Boolean {
        val dir = accounts.noBackupDir
        if (accounts._walletList.value.isNotEmpty() || KeyVault.v1Ids(dir).isNotEmpty()) return false
        val pin = PinVault.hasPin(dir)
        val seeds = PinVault.seedIds(dir)
        if (!pin) seeds.forEach { java.io.File(dir, "${PinVault.SEED_PREFIX}$it.bin").delete() }
        return !pin || seeds.isEmpty()
    }

    suspend fun savePending(activity: Activity): AppModel.SaveResult = pending.use { secret, discarded ->
        cleanAbandonedImports()
        val gate = auth.gate
        val id = accounts.newWalletId()
        val first = withContext(Dispatchers.IO) { firstWallet() }
        val pin = if (first) (pendingPin?.copyOf() ?: if (DebugEndpoints.noAuthVault) KeyGate.TEST_PIN.toByteArray() else null) else null
        if (first && pin == null) return@use AppModel.SaveResult.Failed(AppText(R.string.save_pin_first))
        var offered = false
        val key = if (first) {
            VaultKey.generate()
        } else {
            gate.unlock(if (adding) AppText(R.string.save_prompt_named, pendingName) else AppText(R.string.save_prompt)) ?: return@use AppModel.SaveResult.Cancelled
        }
        try {
            if (discarded()) return@use AppModel.SaveResult.Cancelled
            withContext(Dispatchers.IO) {
                accounts.groups.setImportHalf(id, true)
                gate.vault.sealSeed(key, id, secret)
                if (pin != null) gate.setPin(pin, key)
                saveHook?.invoke("sealed")
                if (discarded()) {
                    runCatching { gate.vault.deleteSeed(id) }
                    if (first) runCatching { gate.destroyAll() }
                    return@withContext AppModel.SaveResult.Cancelled
                }
                pendingId = id
                savedHalfId = id
                accounts.groupNames[id] = pendingName
                accounts.repoFor(id).saveWallet(null, null, null, System.currentTimeMillis(), name = WalletRules.poolAccountName(0, emptyList()))
                AppModel.SaveResult.Ok
            }.also { r ->
                if (r == AppModel.SaveResult.Ok && first) {
                    dropPin()
                    if (!DebugEndpoints.noAuthVault && gate.biometricReady()) {
                        gate.offerOnHome(key)
                        offered = true
                    }
                }
            }
        } catch (e: VaultException) {
            AppModel.SaveResult.Failed(e.message ?: "Vault error")
        } catch (e: java.io.IOException) {
            AppModel.SaveResult.Failed(AppText(R.string.save_no_storage))
        } catch (e: android.database.SQLException) {
            android.util.Log.w("FlickImport", "save: row not stored (${e.javaClass.simpleName})")
            try {
                withContext(Dispatchers.IO) {
                    gate.vault.deleteSeed(id)
                    if (first) gate.destroyAll()
                }
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (x: Exception) {
                android.util.Log.w("FlickImport", "save: cleanup after a failed row write failed (${x.javaClass.simpleName})")
            }
            AppModel.SaveResult.Failed(AppText(R.string.save_no_storage))
        } finally {
            pin?.fill(0)
            if (!offered) key.close()
        }
    } ?: AppModel.SaveResult.Failed(AppText(R.string.save_nothing))

    suspend fun createNow(activity: Activity): AppModel.SaveResult {
        createWallet()
        val r = savePending(activity)
        if (r == AppModel.SaveResult.Ok) finishCreate() else discardPending()
        return r
    }

    suspend fun finishCreate() = withContext(Dispatchers.Default) {
        pending.use { secret, _ ->
            val acct = FlickCore.deriveAccounts(secret, coreNetwork, listOf(0)).single()
            val r = accounts.repoFor(pendingId)
            r.saveWallet(0, acct.address, null, System.currentTimeMillis(), phraseId = acct.address)
            accounts.regroup()
            runCatching { accounts.groups.markOwed(pendingId, backup = true) }
            runCatching { accounts.wallets.saveBtcScan(pendingId, BtcScanState.createdEmpty(System.currentTimeMillis())) }
            val stored = keyFill.fillNew(pendingId, secret)
            if (!stored) runCatching { accounts.wallets.saveBtcScan(pendingId, BtcScanState()) }
            hist.markComplete(pendingId, acct.address)
            runCatching {
                sync.openHistory(r, imported = false)
            }
            Unit
        } ?: return@withContext
        discardPending()
        activateNew(pendingId)
    }

    data class ImportPlan(val gen: Long, val accounts: List<ScannedAccount>, val firstStored: Boolean = false)

    sealed interface ImportStep {
        data object Checking : ImportStep
        data object Confirm : ImportStep
        data object Committing : ImportStep
        data class Opened(val id: Long) : ImportStep
        data object Refused : ImportStep
        data class Failed(val message: String) : ImportStep
    }

    sealed interface Leave {
        data class Abandoned(val first: Boolean) : Leave
        data class Opened(val id: Long) : Leave
    }

    private val importLock = Mutex()
    private val importGen = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var checkFailedGen = -1L
    @Volatile private var checkJob: Job? = null
    @Volatile private var savedHalfId: Long? = null
    @Volatile internal var commitHook: (suspend (String) -> Unit)? = null
    private val _importPlan = MutableStateFlow<ImportPlan?>(null)
    val importPlan: StateFlow<ImportPlan?> = _importPlan
    private val _importStep = MutableStateFlow<ImportStep?>(null)
    val importStep: StateFlow<ImportStep?> = _importStep

    fun takeOpened(): Long? {
        while (true) {
            val s = _importStep.value as? ImportStep.Opened ?: return null
            if (_importStep.compareAndSet(s, null)) return s.id
        }
    }

    fun consumeStep(step: ImportStep) {
        _importStep.compareAndSet(step, null)
    }

    fun startImport() {
        _importStep.value = ImportStep.Checking
        checkJob = scope.launch { runImport() }
    }

    suspend fun runImport() {
        val gen = importGen.get()
        _importStep.value = ImportStep.Checking
        when (checkImport(gen)) {
            Check.CONFIRM, Check.STALE -> Unit
            Check.DIRECT -> finishImportStep(gen)
        }
    }

    private enum class Check { CONFIRM, DIRECT, STALE }

    private suspend fun checkImport(gen: Long): Check = withContext(Dispatchers.Default) {
        val derived = pending.use { secret, _ -> FlickCore.deriveAccounts(secret, coreNetwork, CHECKED) }?.sortedBy { it.index }
            ?: return@withContext Check.STALE
        val scanned = if (derived.map { it.index } != CHECKED) null else try {
            withTimeoutOrNull(CHECK_MS) { scanAccounts(derived.map { it.address }) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("FlickImport", "import check failed (${e.javaClass.simpleName}); account 1 only")
            null
        }
        val complete = scanned
            ?.takeIf { s -> s.size == derived.size && s.indices.all { i -> s[i].complete && s[i].address.equals(derived[i].address, ignoreCase = true) } }
            ?.mapIndexed { i, a -> a.copy(index = derived[i].index) }
        val top = complete?.filter { it.used }?.maxOfOrNull { it.index }
        importLock.withLock {
            if (importGen.get() != gen) return@withContext Check.STALE
            if (complete == null) checkFailedGen = gen
            if (complete == null || top == null || top < 1) return@withContext Check.DIRECT
            _importPlan.value = ImportPlan(gen, complete.filter { it.index <= top })
            _importStep.value = ImportStep.Confirm
            Check.CONFIRM
        }
    }

    private suspend fun finishImportStep(gen: Long) = withContext(NonCancellable + Dispatchers.Default) {
        importLock.withLock {
            if (importGen.get() != gen) return@withContext
            _importStep.value = ImportStep.Committing
            _importStep.value = when (storeFirst(skipHead = checkFailedGen == gen)) {
                First.FAILED -> ImportStep.Failed(AppText(R.string.import_account_save_failed, 1))
                First.REFUSED -> ImportStep.Refused
                First.STORED -> ImportStep.Opened(openImported())
            }
        }
    }

    suspend fun finishImport(): AppModel.ImportFinish {
        finishImportStep(importGen.get())
        return finishOf(_importStep.value)
    }

    private fun finishOf(step: ImportStep?): AppModel.ImportFinish = when (step) {
        is ImportStep.Opened -> AppModel.ImportFinish.Opened(step.id)
        ImportStep.Refused -> AppModel.ImportFinish.Refused
        is ImportStep.Failed -> AppModel.ImportFinish.Failed(step.message)
        else -> AppModel.ImportFinish.Failed(AppText(R.string.import_account_save_failed, 1))
    }

    fun abandonCheck() {
        val gen = importGen.get()
        checkJob?.cancel()
        scope.launch(NonCancellable) {
            importLock.withLock {
                if (importGen.get() == gen && _importStep.value == ImportStep.Checking) {
                    cancelImport()
                    _importStep.value = null
                }
            }
        }
    }

    fun startCommit() {
        if (_importStep.value == ImportStep.Committing) return
        scope.launch { commitImport() }
    }

    suspend fun commitImport(): AppModel.ImportFinish = withContext(NonCancellable + Dispatchers.Default) {
        importLock.withLock {
            val plan = _importPlan.value?.takeIf { it.gen == importGen.get() }
                ?: return@withContext finishOf(_importStep.value)
            _importStep.value = ImportStep.Committing
            val r = commitLocked(plan)
            _importStep.value = when (r) {
                is AppModel.ImportFinish.Opened -> ImportStep.Opened(r.id)
                AppModel.ImportFinish.Refused -> ImportStep.Refused
                is AppModel.ImportFinish.Failed -> ImportStep.Failed(r.message)
            }
            r
        }
    }

    private suspend fun commitLocked(plan: ImportPlan): AppModel.ImportFinish {
        val id = pendingId
        if (!plan.firstStored) {
            if (heldElsewhere(plan)) {
                cancelImport()
                return AppModel.ImportFinish.Refused
            }
            try {
                accounts.groups.setImportOwed(id, plan.accounts.size)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("FlickImport", "import: confirmed count not kept (${e.javaClass.simpleName})")
                return AppModel.ImportFinish.Failed(AppText(R.string.import_account_save_failed, 1))
            }
            when (storeFirst(skipHead = false)) {
                First.REFUSED -> {
                    clearOwed(id)
                    return AppModel.ImportFinish.Refused
                }
                First.FAILED -> {
                    clearOwed(id)
                    return AppModel.ImportFinish.Failed(AppText(R.string.import_account_save_failed, 1))
                }
                First.STORED -> _importPlan.value = plan.copy(firstStored = true)
            }
        }
        commitHook?.invoke("first-stored")
        return when (val rest = storeRest(id, plan.accounts.map { it.index }.filter { it > 0 })) {
            is Rest.Stored -> {
                clearOwed(id)
                saveUsed(id, plan)
                val opened = openImported()
                if (rest.entries.isNotEmpty()) scope.launch { pool?.openStored(rest.entries) }
                AppModel.ImportFinish.Opened(opened)
            }
            is Rest.Missing -> AppModel.ImportFinish.Failed(AppText(R.string.import_account_save_failed, rest.index + 1))
            Rest.Gone -> AppModel.ImportFinish.Failed(AppText(R.string.import_account_save_failed, 2))
        }
    }

    suspend fun leaveImport(): Leave = withContext(NonCancellable + Dispatchers.Default) {
        importLock.withLock {
            val plan = _importPlan.value
            if (plan != null && plan.firstStored && plan.gen == importGen.get()) {
                val id = openImported()
                _importStep.value = ImportStep.Opened(id)
                return@withContext Leave.Opened(id)
            }
            val first = !adding
            cancelImport()
            _importStep.value = null
            Leave.Abandoned(first)
        }
    }

    suspend fun completeOwedImports() = withContext(NonCancellable + Dispatchers.Default) {
        if (!importLock.tryLock()) return@withContext
        try {
            val owed = try {
                accounts.groups.importsOwed()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyMap()
            }
            for ((id, count) in owed) {
                val plan = _importPlan.value
                if (plan != null && plan.gen == importGen.get() && id == pendingId) continue
                when (val rest = storeRest(id, (1 until count).toList())) {
                    is Rest.Stored -> {
                        clearOwed(id)
                        if (rest.entries.isNotEmpty()) scope.launch { pool?.openStored(rest.entries) }
                    }
                    Rest.Gone -> clearOwed(id)
                    is Rest.Missing -> Unit
                }
            }
        } finally {
            importLock.unlock()
        }
    }

    suspend fun cleanAbandonedImports() = withContext(NonCancellable + Dispatchers.IO) {
        if (!importLock.tryLock()) return@withContext
        try {
            val marked = try {
                accounts.groups.importHalfIds()
            } catch (_: Exception) {
                return@withContext
            }
            if (marked.isEmpty()) return@withContext
            val recovered = try {
                accounts.wallets.recoveredIds()
            } catch (_: Exception) {
                return@withContext
            }
            val all = try {
                accounts.wallets.all()
            } catch (_: Exception) {
                return@withContext
            }
            val keep = savedHalfId
            for (id in marked) {
                if (id == keep) continue
                val row = all.firstOrNull { it.id == id }
                if (id in recovered || row?.address != null) {
                    clearHalf(id)
                    continue
                }
                android.util.Log.w("FlickImport", "import: removing an abandoned import's saved phrase")
                runCatching { auth.gate.vault.deleteSeed(accounts.vaultIds[id] ?: id) }
                runCatching { accounts.vaultFor(id).destroy() }
                if (row != null) runCatching { accounts.wallets.removeRows(id) }
                clearOwed(id)
                clearHalf(id)
            }
        } finally {
            importLock.unlock()
        }
    }

    private suspend fun clearHalf(id: Long) {
        try {
            accounts.groups.setImportHalf(id, false)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("FlickImport", "import: half-saved mark not cleared (${e.javaClass.simpleName})")
        }
    }

    private suspend fun clearOwed(id: Long) {
        try {
            accounts.groups.setImportOwed(id, null)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("FlickImport", "import: confirmed count not cleared (${e.javaClass.simpleName})")
        }
    }

    private suspend fun heldElsewhere(plan: ImportPlan): Boolean = withContext(Dispatchers.IO) {
        val mine = plan.accounts.map { it.address.lowercase() }.toSet()
        accounts.wallets.all().any { w -> w.id != pendingId && w.address?.let { it.lowercase() in mine } == true }
    }

    private sealed interface Rest {
        data class Stored(val entries: List<WalletEntry>) : Rest
        data class Missing(val index: Int) : Rest
        data object Gone : Rest
    }

    private suspend fun groupOf(id: Long) =
        accounts.groups.groups().firstOrNull { g -> accounts.groups.accounts(g.id).any { it.id == id && it.address != null } }

    private suspend fun storeRest(id: Long, wanted: List<Int>): Rest = try {
        val group = groupOf(id)
        if (group == null) {
            Rest.Gone
        } else {
            val held = accounts.groups.accounts(group.id).mapNotNull { it.accountIndex }.toSet()
            val allowed = (listOf(0) + wanted).toSet()
            if (0 !in held || held.any { it !in allowed } || held.sorted() != held.indices.toList()) {
                Rest.Gone
            } else {
                val todo = wanted.filter { it !in held }
                if (todo.isEmpty()) {
                    Rest.Stored(emptyList())
                } else {
                    val entries = pool?.storeIndexes(group.id, todo)
                    if (entries == null) {
                        Rest.Missing(todo.first())
                    } else {
                        runCatching { accounts.vaultIds = accounts.groups.vaultMap() }
                        Rest.Stored(entries)
                    }
                }
            }
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.w("FlickImport", "import: accounts not stored (${e.javaClass.simpleName})")
        Rest.Missing(wanted.firstOrNull() ?: 1)
    }

    private suspend fun saveUsed(id: Long, plan: ImportPlan) {
        try {
            groupOf(id)?.phraseId?.let { p -> accounts.wallets.saveScan(p, plan.accounts.filter { it.used }.map { it.index }) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("FlickImport", "import: used indexes not kept (${e.javaClass.simpleName})")
        }
    }

    private enum class First { STORED, REFUSED, FAILED }

    private suspend fun storeFirst(skipHead: Boolean): First {
        var failedSave = false
        val saved = pending.use { secret, _ ->
            val r = accounts.repoFor(pendingId)
            try {
                val a = FlickCore.deriveAccounts(secret, coreNetwork, listOf(0)).single()
                r.saveWallet(0, a.address, null, System.currentTimeMillis(), phraseId = a.address)
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                cancelImport()
                return@use false
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("FlickImport", "import: account 1 not stored (${e.javaClass.simpleName})")
                cancelImport()
                failedSave = true
                return@use null
            }
            clearHalf(pendingId)
            keyFill.fillNew(pendingId, secret)
            try {
                accounts.regroup()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("FlickImport", "import: regroup failed (${e.javaClass.simpleName}); the next start regroups")
            }
            if (online() && !skipHead) runCatching {
                withTimeoutOrNull(HEAD_MS) { readHead(r) }
            }
            true
        }
        return when {
            failedSave -> First.FAILED
            saved != true -> First.REFUSED
            else -> First.STORED
        }
    }

    private suspend fun readHead(r: WalletRepository) {
        sync.openHistory(r, imported = true)
    }

    private suspend fun openImported(): Long {
        val id = pendingId
        try {
            hist.markImported(id)
            discardPending()
            activateImported(id)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("FlickImport", "import: stored, open failed (${e.javaClass.simpleName})")
        }
        return id
    }

    private suspend fun cancelImport() = withContext(Dispatchers.IO) {
        discardPending()
        if (accounts._walletList.value.isNotEmpty() || accounts.otherPhrasesStored(except = pendingId.takeIf { it != 0L } ?: 1L)) {
            val half = accounts.wallets.all().firstOrNull { it.id == pendingId && it.address == null }
            if (half != null) {
                runCatching { auth.gate.vault.deleteSeed(accounts.vaultIds[half.id] ?: half.id) }
                runCatching { accounts.vaultFor(half.id).destroy() }
                runCatching { accounts.wallets.removeRows(half.id) }
                clearHalf(half.id)
            }
            pendingId = 0
            return@withContext
        }
        accounts.vaultFor(1).destroy()
        auth.gate.dropPendingOffer()
        auth.gate.destroyAll()
        dropPin()
        runCatching { endpoints.resetAll() }
        runCatching { btcw.wipeOwn() }
        clearLastRemoved()
        store.wipe()
    }

    private companion object {
        val CHECKED = (0..4).toList()
        const val CHECK_MS = 15_000L
        const val HEAD_MS = 6_000L
    }
}
