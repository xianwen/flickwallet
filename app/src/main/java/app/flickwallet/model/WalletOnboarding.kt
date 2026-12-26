package app.flickwallet.model

import android.app.Activity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.flickwallet.core.CoreFailure
import app.flickwallet.core.FlickCore
import app.flickwallet.core.Network
import app.flickwallet.core.security.VaultException
import app.flickwallet.data.eth.ScannedAccount
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.WalletRules
import app.flickwallet.data.sync.SyncEngine

import app.flickwallet.core.security.KeyVault
import app.flickwallet.core.security.PinVault
import app.flickwallet.core.security.VaultKey
import app.flickwallet.data.btc.BtcScanState
import app.flickwallet.data.store.WalletEntry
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
) {
    private val sync: SyncEngine get() = syncOf()
    private val store: Store get() = storeOf()
    private val endpoints: Endpoints get() = endpointsOf()

    private val pending = PendingSecret()
    val pendingWords: List<String> get() = pending.words
    @Volatile
    var checkPositions: List<Int> = emptyList()
        private set
    @Volatile
    var scanned: List<ScannedAccount> = emptyList()
        private set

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
        checkPositions = (0 until 12).shuffled().take(3).sorted()
        words
    }

    fun discardPending() {
        pending.discard()
    }

    suspend fun importPhrase(phrase: String): AppModel.ImportResult = withContext(Dispatchers.Default) {
        discardPending()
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
        pending.use { secret, _ ->
            val id0 = FlickCore.deriveAccounts(secret, coreNetwork, listOf(0)).single().address
            accounts._walletList.value.firstOrNull { e ->
                e.phraseId?.equals(id0, ignoreCase = true)
                    ?: (e.accountIndex?.let { i -> FlickCore.deriveAccounts(secret, coreNetwork, listOf(i)).single().address.equals(e.address, ignoreCase = true) } == true)
            }
        }
    }

    internal val holdsPendingPhrase: Boolean get() = pending.holds

    @Volatile
    var importDuplicate: String? = null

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
        val gate = auth.gate
        val id = accounts.newWalletId()
        val first = withContext(Dispatchers.IO) { firstWallet() }
        val pin = if (first) (pendingPin?.copyOf() ?: if (DebugEndpoints.noAuthVault) KeyGate.TEST_PIN.toByteArray() else null) else null
        if (first && pin == null) return@use AppModel.SaveResult.Failed("Set a PIN first.")
        var offered = false
        val key = if (first) {
            VaultKey.generate()
        } else {
            gate.unlock(if (adding) "Save $pendingName" else "Save your wallet") ?: return@use AppModel.SaveResult.Cancelled
        }
        try {
            if (discarded()) return@use AppModel.SaveResult.Cancelled
            withContext(Dispatchers.IO) {
                gate.vault.sealSeed(key, id, secret)
                if (pin != null) gate.setPin(pin, key)
                saveHook?.invoke("sealed")
                if (discarded()) {
                    runCatching { gate.vault.deleteSeed(id) }
                    if (first) runCatching { gate.destroyAll() }
                    return@withContext AppModel.SaveResult.Cancelled
                }
                pendingId = id
                accounts.groupNames[id] = pendingName
                accounts.repoFor(id).saveWallet(null, null, null, System.currentTimeMillis(), name = pendingName)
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
            AppModel.SaveResult.Failed("Can't save. Free up storage.")
        } finally {
            pin?.fill(0)
            if (!offered) key.close()
        }
    } ?: AppModel.SaveResult.Failed("Nothing to save.")

    suspend fun finishCreate() = withContext(Dispatchers.Default) {
        pending.use { secret, _ ->
            val acct = FlickCore.deriveAccounts(secret, coreNetwork, listOf(0)).single()
            val r = accounts.repoFor(pendingId)
            r.saveWallet(0, acct.address, null, System.currentTimeMillis(), phraseId = acct.address)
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

    suspend fun scanAccounts(): List<ScannedAccount> = withContext(Dispatchers.Default) {
        pending.use { secret, _ ->
            val accounts = FlickCore.deriveAccounts(secret, coreNetwork, (0..4).toList())
            scanned = sync.scanAccounts(accounts.map { it.address })
            runCatching { this@WalletOnboarding.accounts.wallets.saveScan(accounts[0].address, scanned.filter { it.used }.map { it.index }) }
            scanned
        } ?: error("no pending wallet")
    }

    suspend fun chooseAccount(index: Int): Boolean = withContext(Dispatchers.Default) {
        val saved = pending.use { secret, _ ->
            val derived = FlickCore.deriveAccounts(secret, coreNetwork, listOf(0, index).distinct())
            val address = scanned.firstOrNull { it.index == index }?.address ?: derived.first { it.index == index }.address
            val r = accounts.repoFor(pendingId)
            try {
                r.saveWallet(index, address, null, System.currentTimeMillis(), phraseId = derived.first { it.index == 0 }.address)
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                importDuplicate = accounts._walletList.value.firstOrNull { it.address.equals(address, ignoreCase = true) }?.name ?: ""
                cancelImport()
                return@use false
            }
            keyFill.fillNew(pendingId, secret)
            runCatching {
                sync.openHistory(r, imported = true)
            }
            true
        }
        if (saved != true) return@withContext false
        hist.markImported(pendingId)
        discardPending()
        activateNew(pendingId)
        true
    }

    suspend fun cancelImport() = withContext(Dispatchers.IO) {
        discardPending()
        if (accounts._walletList.value.isNotEmpty() || accounts.otherPhrasesStored(except = pendingId.takeIf { it != 0L } ?: 1L)) {
            val half = accounts.wallets.all().firstOrNull { it.id == pendingId && it.address == null }
            if (half != null) {
                runCatching { auth.gate.vault.deleteSeed(accounts.vaultIds[half.id] ?: half.id) }
                runCatching { accounts.vaultFor(half.id).destroy() }
                runCatching { accounts.wallets.removeRows(half.id) }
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
}
