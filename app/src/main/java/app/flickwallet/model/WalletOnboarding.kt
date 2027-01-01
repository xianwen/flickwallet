package app.flickwallet.model

import app.flickwallet.R
import android.app.Activity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
import app.flickwallet.core.WalletNaming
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
import app.flickwallet.data.store.ReplaceWatch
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
    private val activateNew: suspend (id: Long, gen: Long) -> Unit,
    private val online: () -> Boolean = { true },
    private val pool: AccountPool? = null,
    private val scanAccounts: suspend (List<String>) -> List<ScannedAccount> = { throw java.io.IOException("no account check") },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val activateImported: suspend (id: Long, gen: Long) -> Unit = activateNew,
    private val wipeAll: suspend (ownServers: Boolean) -> AppModel.RemoveResult = { AppModel.RemoveResult.NotRemoved },
    private val retireReplaced: suspend (Long) -> Unit = {},
) {

    private val sync: SyncEngine get() = syncOf()
    private val store: Store get() = storeOf()
    private val endpoints: Endpoints get() = endpointsOf()

    private val pending = PendingSecret()
    val pendingWords: List<String> get() = pending.words

    @Volatile
    private var pendingId: Long = 1

    @Volatile
    private var pendingGen: Long = 0

    fun clearPendingId() {
        pendingId = 0
    }

    @Volatile
    private var pendingN: Int = 1

    @Volatile
    private var pendingText: String? = null

    val pendingName: String get() = pendingText ?: GeneratedNames.shown(WalletRules.NameKind.WALLET, pendingN)

    suspend fun takenWalletNames(): List<String> = WalletRules.taken(WalletRules.NameKind.WALLET, walletNames())

    suspend fun nextWalletName(): String = GeneratedNames.shown(WalletRules.NameKind.WALLET, nextN())

    internal fun namesFor(walletText: String?, indexes: List<Int>): Map<Int, WalletRules.StoredName> {
        val given = mutableListOf<WalletRules.StoredName>()
        return indexes.sorted().associateWith { i -> WalletRules.newAccountName(walletText, i, given).also { given += it } }
    }

    private suspend fun nextN(): Int = WalletRules.nextWalletN(walletNames())

    private suspend fun walletNames(): List<WalletRules.StoredName> {
        fun accountNames(list: List<app.flickwallet.data.store.WalletEntry>) = list.filter { it.nameN == null }.map { it.stored }
        return try {
            accounts.groups.groups().map { it.stored } + accountNames(accounts._walletList.value.filter { it.groupId == null })
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            accountNames(accounts._walletList.value)
        }
    }

    val adding: Boolean get() = accounts._walletList.value.isNotEmpty()

    suspend fun createWallet(): List<String> {
        saveHook?.invoke("waiting")
        return saveLock.withLock { createLocked() }
    }

    private suspend fun createLocked(): List<String> = withContext(Dispatchers.Default) {
        discardPending()
        pendingN = nextN()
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

    @Volatile private var replaceWatch: Long? = null

    fun discardPending() {
        replaceWatch = null
        pending.discard()
        importGen.incrementAndGet()
        _importPlan.value = null
        savedHalfId = null
    }

    suspend fun importPhrase(phrase: String, replace: Long? = null): AppModel.ImportResult = saveLock.withLock {
        importLocked(phrase).also { if (it == AppModel.ImportResult.Ok) replaceWatch = replace }
    }

    private suspend fun importLocked(phrase: String): AppModel.ImportResult = withContext(Dispatchers.Default) {
        discardPending()
        _importStep.value = null
        pendingN = nextN()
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
            if (e.watch) return@firstOrNull false
            e.groupAddress?.equals(id0, ignoreCase = true)
                ?: (e.accountIndex?.let { i -> FlickCore.deriveAccounts(secret, coreNetwork, listOf(i)).single().address.equals(e.address, ignoreCase = true) } == true)
        }
    }

    suspend fun checkPhrase(words: List<String>): AppModel.PhraseState = withContext(Dispatchers.Default) {
        val secret = try {
            FlickCore.importPhrase(words.joinToString(" "))
        } catch (_: CoreFailure) {
            return@withContext AppModel.PhraseState.Invalid
        }
        secret.use { s -> duplicateOf(s)?.let { AppModel.PhraseState.Duplicate(it) } ?: watchedBy(s) ?: AppModel.PhraseState.Valid }
    }

    private fun watchedBy(secret: WalletSecret): AppModel.PhraseState.Watched? {
        val id0 = FlickCore.deriveAccounts(secret, coreNetwork, listOf(0)).single().address
        val e = accounts._walletList.value.firstOrNull { it.watch && it.target?.let { t -> t.chain == app.flickwallet.core.ChainKind.ETH && t.value.equals(id0, ignoreCase = true) } == true }
            ?: return null
        return AppModel.PhraseState.Watched(e, id0)
    }

    internal val holdsPendingPhrase: Boolean get() = pending.holds

    @Volatile private var pendingPin: ByteArray? = null

    @Volatile internal var saveHook: (suspend (String) -> Unit)? = null

    private val saveLock = Mutex()

    @Volatile private var savingId: Long? = null

    fun holdPin(pin: ByteArray) {
        dropPin()
        pendingPin = pin.copyOf()
    }

    fun pinForFirstSave(): ByteArray? = pendingPin?.copyOf() ?: if (DebugEndpoints.noAuthVault) KeyGate.TEST_PIN.toByteArray() else null

    fun dropPin() {
        pendingPin?.fill(0)
        pendingPin = null
    }

    private fun firstWallet(rows: List<WalletEntry>): Boolean {
        val view = accounts.wipe.view()
        if (rows.any { it.saved } || view.v1Ids().isNotEmpty()) return false
        val pin = view.hasPin()
        val seeds = view.seedIds()
        if (!pin) seeds.filter { id -> rows.none { it.id == id } }.forEach(::discardSeed)
        return !pin || seeds.isEmpty()
    }

    private fun discardSeed(id: Long) {
        val wipe = accounts.wipe
        try {
            val entry = wipe.record(app.flickwallet.core.security.SecretWipe.Owner.Wallet(id), wipe.seedItems(id))
            if (entry == null) {
                auth.gate.vault.deleteSeed(id)
                return
            }
            wipe.finish(wipe.markCommitted(entry), aliasesToo = true)
        } catch (e: Exception) {
            android.util.Log.w("FlickImport", "save: seed not discarded (${e.javaClass.simpleName})")
        }
    }

    suspend fun savePending(activity: Activity, name: String? = null): AppModel.SaveResult {
        saveHook?.invoke("waiting")
        return saveLock.withLock { saveLocked(activity, name) }
    }

    private suspend fun saveLocked(activity: Activity, name: String? = null): AppModel.SaveResult = (pending.use { secret, discarded ->
        cleanAbandonedImports()
        val gate = auth.gate
        val (id, first) = try {
            val id = accounts.newWalletId()
            id to withContext(Dispatchers.IO) { firstWallet(accounts.wallets.all()) }
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (e: Exception) {
            android.util.Log.w("FlickImport", "save: wallets not read (${e.javaClass.simpleName})")
            return@use AppModel.SaveResult.Failed(AppText(R.string.rekey_not_saved_retry))
        }
        pendingText = when (val c = WalletNaming.check(name.orEmpty(), takenWalletNames())) {
            is WalletNaming.Check.Ok -> c.name
            WalletNaming.Check.Blank -> null
            is WalletNaming.Check.Taken -> return@use AppModel.SaveResult.Failed(AppText(R.string.naming_taken))
            is WalletNaming.Check.TooLong -> return@use AppModel.SaveResult.Failed(AppText(R.string.naming_too_long, WalletRules.MAX_NAME))
        }
        val firstName = (WalletNaming.account(pendingText, 0, emptyList()) as? WalletNaming.AccountName.Typed)?.name
        val pin = if (first) (pendingPin?.copyOf() ?: if (DebugEndpoints.noAuthVault) KeyGate.TEST_PIN.toByteArray() else null) else null
        if (first && pin == null) return@use AppModel.SaveResult.Failed(AppText(R.string.save_pin_first))
        var offered = false
        val key = if (first) {
            VaultKey.generate()
        } else {
            gate.unlock(if (adding) AppText(R.string.save_prompt_named, pendingName) else AppText(R.string.save_prompt)) ?: return@use AppModel.SaveResult.Cancelled
        }
        savingId = id
        try {
            if (discarded()) return@use AppModel.SaveResult.Cancelled
            withContext(Dispatchers.IO) {
                val gen = accounts.wallets.generation
                accounts.groups.setImportHalf(id, true)
                gate.vault.sealSeed(key, id, secret)
                if (pin != null) gate.setPin(pin, key)
                saveHook?.invoke("sealed")
                if (discarded()) {
                    discardSeed(id)
                    if (first) runCatching { gate.destroyAll() }
                    return@withContext AppModel.SaveResult.Cancelled
                }
                pendingId = id
                pendingGen = gen
                savedHalfId = id
                accounts.groupNames[id] = pendingN
                pendingText?.let { accounts.groupTexts[id] = it } ?: accounts.groupTexts.remove(id)
                accounts.repoFor(id).saveWallet(null, null, null, System.currentTimeMillis(), name = firstName, nameAuto = firstName != null)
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
        } catch (e: app.flickwallet.data.store.MalformedIdList) {
            android.util.Log.w("FlickImport", "save: import marks not readable")
            AppModel.SaveResult.Failed(AppText(R.string.rekey_not_saved_retry))
        } catch (e: VaultException) {
            AppModel.SaveResult.Failed(e.message ?: AppText(R.string.account_vault_error))
        } catch (e: java.io.IOException) {
            AppModel.SaveResult.Failed(AppText(R.string.save_no_storage))
        } catch (e: android.database.SQLException) {
            android.util.Log.w("FlickImport", "save: row not stored (${e.javaClass.simpleName})")
            try {
                withContext(Dispatchers.IO) {
                    if (accounts.wallets.all().none { it.id == id }) {
                        discardSeed(id)
                        if (first) gate.destroyAll()
                    }
                }
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (x: Exception) {
                android.util.Log.w("FlickImport", "save: cleanup after a failed row write failed (${x.javaClass.simpleName})")
            }
            AppModel.SaveResult.Failed(AppText(R.string.save_no_storage))
        } finally {
            savingId = null
            pin?.fill(0)
            if (!offered) key.close()
        }
    } ?: AppModel.SaveResult.Failed(AppText(R.string.save_nothing))).also {
        saveHook?.invoke("saved")
    }

    suspend fun createNow(activity: Activity, name: String? = null): AppModel.SaveResult {
        saveHook?.invoke("waiting")
        try {
            return saveLock.withLock {
                saveHook?.invoke("locked")
                createLocked()
                val r = saveLocked(activity, name)
                if (r == AppModel.SaveResult.Ok) finishCreate() else discardPending()
                r
            }
        } finally {
            createsEnded.incrementAndGet()
        }
    }

    internal val createsEnded = java.util.concurrent.atomic.AtomicInteger()

    suspend fun finishCreate() = withContext(Dispatchers.Default) {
        pending.use { secret, _ ->
            val acct = FlickCore.deriveAccounts(secret, coreNetwork, listOf(0)).single()
            val r = accounts.repoFor(pendingId)
            r.saveWallet(0, acct.address, null, System.currentTimeMillis(), groupAddress = acct.address)
            accounts.regroup()
            markBackupOwed(pendingId, acct.address)
            runCatching { accounts.wallets.saveBtcScan(pendingId, BtcScanState.createdEmpty(System.currentTimeMillis())) }
            val stored = keyFill.fillNew(pendingId, secret)
            if (!stored) markFullScan(pendingId, acct.address)
            hist.markComplete(pendingId, acct.address)
            runCatching {
                sync.openHistory(r, imported = false)
            }
            Unit
        } ?: return@withContext
        discardPending()
        activateNew(pendingId, pendingGen)
    }

    private val backupMarkOwed = java.util.concurrent.ConcurrentHashMap<Long, String>()
    private val fullScanOwed = java.util.concurrent.ConcurrentHashMap<Long, String>()

    private suspend fun markBackupOwed(id: Long, groupAddress: String) {
        if (owedWrite("backup card not marked") { accounts.groups.markOwed(id, backup = true) }) backupMarkOwed.remove(id) else backupMarkOwed[id] = groupAddress
    }

    private suspend fun markFullScan(id: Long, groupAddress: String) {
        if (owedWrite("full Bitcoin scan not marked") { accounts.wallets.owesFullScan(id) }) fullScanOwed.remove(id) else fullScanOwed[id] = groupAddress
    }

    private suspend fun owedWrite(what: String, write: suspend () -> Unit): Boolean = try {
        write()
        true
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.w("FlickAccounts", "new wallet: $what (${e.javaClass.simpleName}); retried when Home opens")
        false
    }

    suspend fun retryNewWalletWrites() {
        val listed = accounts._walletList.value.associate { it.id to it.groupAddress }
        for ((id, p) in backupMarkOwed.toList()) if (listed[id] == p) markBackupOwed(id, p) else if (id in listed) backupMarkOwed.remove(id, p)
        for ((id, p) in fullScanOwed.toList()) if (listed[id] == p) markFullScan(id, p) else if (id in listed) fullScanOwed.remove(id, p)
    }

    data class ImportPlan(
        val gen: Long,
        val accounts: List<ScannedAccount>,
        val firstStored: Boolean = false,
        val names: Map<Int, WalletRules.StoredName> = emptyMap(),
        val single: Boolean = false,
        val unavailable: Boolean = false,
        val address: String? = null,
        val chains: Map<Int, List<app.flickwallet.core.ChainKey>> = emptyMap(),
    )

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

    private suspend fun chainKeysOf(indexes: List<Int>): Map<Int, List<app.flickwallet.core.ChainKey>> = try {
        pending.use { secret, _ -> FlickCore.chainKeys(secret, coreNetwork, indexes, app.flickwallet.core.NetworkOrder.supported(coreNetwork)) }?.groupBy { it.index }.orEmpty()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.w("FlickImport", "import review: addresses not derived (${e.javaClass.simpleName})")
        emptyMap()
    }

    private suspend fun checkImport(gen: Long): Check = withContext(Dispatchers.Default) {
        val derived = pending.use { secret, _ -> FlickCore.deriveAccounts(secret, coreNetwork, CHECKED) }?.sortedBy { it.index }
            ?: return@withContext Check.STALE
        val scanned = if (derived.map { it.index } != CHECKED) null else try {
            limited(CHECK_MS) { scanAccounts(derived.map { it.address }) }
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
        val shownIndexes = if (complete == null || top == null || top < 1) listOf(0) else (0..top).toList()
        val chainKeys = chainKeysOf(shownIndexes)
        importLock.withLock {
            if (importGen.get() != gen) return@withContext Check.STALE
            if (complete == null) checkFailedGen = gen
            if (complete == null || top == null || top < 1) {
                val first = complete?.firstOrNull { it.index == 0 }
                _importPlan.value = ImportPlan(
                    gen, listOfNotNull(first), single = true, unavailable = first == null, address = first?.address ?: derived.firstOrNull()?.address, chains = chainKeys,
                )
                _importStep.value = ImportStep.Confirm
                return@withContext Check.CONFIRM
            }
            val listed = complete.filter { it.index <= top }
            _importPlan.value = ImportPlan(gen, listed, names = namesFor(pendingText, listed.map { it.index }), chains = chainKeys)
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

    fun abandonCheck(): Job {
        val gen = importGen.get()
        checkJob?.cancel()
        return scope.launch(start = CoroutineStart.ATOMIC) {
            withContext(NonCancellable) {
                importLock.withLock {
                    if (importGen.get() == gen && _importStep.value == ImportStep.Checking) {
                        cancelImport()
                        _importStep.value = null
                    }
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
            val r = if (plan.unavailable) commitFirstOnly() else commitLocked(plan)
            _importStep.value = when (r) {
                is AppModel.ImportFinish.Opened -> ImportStep.Opened(r.id)
                AppModel.ImportFinish.Refused -> ImportStep.Refused
                is AppModel.ImportFinish.Failed -> ImportStep.Failed(r.message)
            }
            r
        }
    }

    private suspend fun commitFirstOnly(): AppModel.ImportFinish = when (storeFirst(skipHead = true)) {
        First.FAILED -> AppModel.ImportFinish.Failed(AppText(R.string.import_account_save_failed, 1))
        First.REFUSED -> AppModel.ImportFinish.Refused
        First.STORED -> AppModel.ImportFinish.Opened(openImported())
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
            val saving = savingId
            for (id in marked) {
                if (id == keep || id == saving) continue
                val row = all.firstOrNull { it.id == id }
                if (id in recovered || row?.saved == true) {
                    clearHalf(id)
                    continue
                }
                android.util.Log.w("FlickImport", "import: removing an abandoned import's saved phrase")
                if (!accounts.discardUnsaved(id, marked = true, owned = { id != savedHalfId && id != savingId })) continue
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
        val replaced = replaceWatch
        accounts.wallets.all().any { w -> w.id != pendingId && w.id != replaced && w.address?.let { it.lowercase() in mine } == true }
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
            groupOf(id)?.groupAddress?.let { p -> accounts.wallets.saveScan(p, plan.accounts.filter { it.used }.map { it.index }) }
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
            val watchId = replaceWatch
            val replaced = try {
                val a = FlickCore.deriveAccounts(secret, coreNetwork, listOf(0)).single()
                val now = System.currentTimeMillis()
                val replaced = watchId?.let { w -> replaceStore(w, a.address, now) }
                if (replaced == null || replaced == ReplaceWatch.Gone) r.saveWallet(0, a.address, null, now, groupAddress = a.address)
                replaced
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
            if (replaced is ReplaceWatch.Replaced && watchId != null) {
                runCatching { replaceHook?.invoke("stored") }
                runCatching { retireReplaced(watchId) }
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
                limited(HEAD_MS) { readHead(r) }
            }
            true
        }
        return when {
            failedSave -> First.FAILED
            saved != true -> First.REFUSED
            else -> First.STORED
        }
    }

    private suspend fun replaceStore(watchId: Long, address: String, nowMs: Long): ReplaceWatch =
        accounts.groups.replaceWatch(watchId, pendingId, address, nowMs) { app.flickwallet.core.security.KeyVault.exists(accounts.noBackupDir, it) }

    @Volatile internal var replaceHook: (suspend (String) -> Unit)? = null

    @Volatile internal var limitDispatcher: CoroutineDispatcher? = null

    private suspend fun <T> limited(ms: Long, block: suspend CoroutineScope.() -> T): T? {
        val d = limitDispatcher ?: return withTimeoutOrNull(ms, block)
        return withContext(d) { withTimeoutOrNull(ms, block) }
    }

    private suspend fun readHead(r: WalletRepository) {
        sync.openHistory(r, imported = true)
    }

    private suspend fun openImported(): Long {
        val id = pendingId
        try {
            hist.markImported(id)
            discardPending()
            activateImported(id, pendingGen)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("FlickImport", "import: stored, open failed (${e.javaClass.simpleName})")
        }
        return id
    }

    private suspend fun cancelImport() = withContext(Dispatchers.IO) {
        discardPending()
        val own = pendingId.takeIf { it != 0L } ?: 1L
        val otherFiles = try {
            accounts.wipe.view().storedIds().any { it != own }
        } catch (e: Exception) {
            android.util.Log.w("FlickImport", "import: stored phrases not read (${e.javaClass.simpleName})")
            true
        }
        val otherRows = try {
            accounts.otherPhrasesStored(except = own)
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (e: Exception) {
            android.util.Log.w("FlickImport", "import: stored rows not read (${e.javaClass.simpleName})")
            true
        }
        if (accounts._walletList.value.isNotEmpty() || otherFiles || otherRows) {
            val half = accounts.wallets.all().firstOrNull { it.id == pendingId && !it.saved }
            if (half != null && accounts.discardUnsaved(half.id, marked = true)) clearHalf(half.id)
            pendingId = 0
            return@withContext
        }
        auth.gate.dropPendingOffer()
        dropPin()
        wipeAll(false)
        pendingId = 0
    }

    internal companion object {
        val CHECKED = (0..4).toList()
        const val CHECK_MS = 15_000L
        const val HEAD_MS = 6_000L
    }
}
