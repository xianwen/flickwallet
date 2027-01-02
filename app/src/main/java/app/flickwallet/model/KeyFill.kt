package app.flickwallet.model

import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.flickwallet.core.ChainKind
import app.flickwallet.core.FlickCore
import app.flickwallet.core.Network
import app.flickwallet.core.WalletSecret
import app.flickwallet.core.security.VaultException
import app.flickwallet.core.security.VaultKey
import app.flickwallet.data.store.FillResult
import app.flickwallet.data.store.PoolPlan
import app.flickwallet.data.store.WalletEntry

import app.flickwallet.BuildConfig
internal class KeyFill(
    private val scope: CoroutineScope,
    private val accounts: AccountSession,
    private val auth: AuthGate,
    private val coreNetwork: Network,
    private val prefsOf: () -> SharedPreferences,
    private val showRecovered: suspend (Collection<Long>) -> Unit,
    private val onStored: () -> Unit,
    private val refresh: (Long) -> Unit,
    private val keysStored: (ChainKind, Set<Long>) -> Unit,
    private val readAll: () -> Unit,
    private val noteError: (Long, String) -> Unit,
) {
    private val lock = Mutex()

    @Volatile var afterNoAuthCheckForTest: (suspend () -> Unit)? = null

    private val chains = app.flickwallet.core.NetworkOrder.supported(coreNetwork)

    suspend fun keyMissing(chain: ChainKind): Boolean = withContext(Dispatchers.IO) { accounts.groups.missingChainKey(chain).isNotEmpty() }

    private suspend fun missingIds(): Set<Long> = ChainReady.KEYS.keys.flatMapTo(HashSet()) { accounts.groups.missingChainKey(it) }

    suspend fun walletsMissingKeys(): List<WalletEntry> = missingOrNull() ?: emptyList()

    private suspend fun missingOrNull(): List<WalletEntry>? = withContext(Dispatchers.IO) {
        accounts.recoverWallets()
        accounts.readOrUnavailable {
            val pending = accounts.wallets.pendingRecovery()
            val ids = missingIds() - pending.map { it.id }.toSet()
            val active = accounts.activeId
            pending + accounts.wallets.list().filter { it.id in ids }.sortedBy { if (it.id == active) -1L else it.position }
        }
    }

    suspend fun markKeysReady() = withContext(Dispatchers.IO) {
        accounts.recoverWallets()
        val pending = accounts.readOrUnavailable { accounts.wallets.pendingRecovery() } ?: return@withContext
        if (pending.isNotEmpty()) return@withContext
        for (chain in ChainReady.KEYS.keys) if (!keyMissing(chain)) ChainReady.set(prefsOf(), chain, true)
    }

    private suspend fun fillWallet(plan: suspend () -> PoolPlan?, secret: WalletSecret, readNew: Boolean, opened: Long? = null): Pair<PoolPlan, FillResult>? = lock.withLock {
        accounts.regroup()
        val p = plan() ?: return@withLock null
        val before = if (readNew) missingIds() else emptySet()
        val rows = withContext(Dispatchers.Default) { FlickCore.chainKeys(secret, coreNetwork, p.derive, chains) }
        val r = accounts.groups.applyKeys(p.groupId, rows, opened)
        if (r.mismatched.isNotEmpty() && BuildConfig.DEBUG) android.util.Log.w("FlickPool", "stored public data differs from the seed: ${r.mismatched}")
        onStored()
        p.held.values.map { it.id }.filter { it in before && it !in r.mismatched }.forEach(refresh)
        p to r
    }

    private suspend fun fill(e: WalletEntry, secret: WalletSecret): Boolean {
        accounts.provenIndex(e, secret)
        val (p, r) = fillWallet({ accounts.groups.poolPlanFor(e.id) }, secret, readNew = false, opened = e.id) ?: run {
            noteError(e.id, "no wallet group")
            return false
        }
        markKeysReady()
        return p.held.values.any { it.id == e.id } && e.id !in r.mismatched
    }

    fun fillPool(accountId: Long, secret: WalletSecret): Job? {
        val share = runCatching { secret.share() }.getOrNull() ?: return null
        return scope.launch(Dispatchers.Default) {
            share.use { s -> runCatching { fillWallet({ accounts.groups.poolPlanFor(accountId) }, s, readNew = true, opened = accountId) } }
        }
    }

    suspend fun fillGroup(groupId: Long, secret: WalletSecret) {
        fillWallet({ accounts.groups.poolPlan(groupId) }, secret, readNew = false)
    }

    suspend fun awaitFills() = lock.withLock { }

    suspend fun fillNew(id: Long, secret: WalletSecret): Boolean {
        val ok = try {
            accounts.wallets.list().firstOrNull { it.id == id }?.let { fill(it, secret) } ?: false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            noteError(id, e.message ?: e.javaClass.simpleName)
            false
        }
        return ok
    }

    suspend fun storeMissingKeys(key: VaultKey): List<Long> = withContext(Dispatchers.IO) {
        val done = ArrayList<Long>()
        val lacked = ChainReady.KEYS.keys.associateWith { accounts.groups.missingChainKey(it) }
        for (e in walletsMissingKeys()) {
            if (e.accountIndex != null && e.id !in missingIds()) {
                done += e.id
                continue
            }
            val secret = try {
                auth.gate.openSeed(key, e.id)
            } catch (_: VaultException) {
                continue
            }
            try {
                secret.use { fill(e, it) }
                done += e.id
            } catch (x: kotlinx.coroutines.CancellationException) {
                throw x
            } catch (x: Exception) {
                noteError(e.id, x.message ?: x.javaClass.simpleName)
            }
        }
        markKeysReady()
        for ((chain, before) in lacked) (before - accounts.groups.missingChainKey(chain)).takeIf { it.isNotEmpty() }?.let { keysStored(chain, it) }
        done
    }

    suspend fun fillAtUnlock(key: VaultKey): Boolean {
        val missing = missingOrNull() ?: return false
        if (missing.isEmpty()) {
            markKeysReady()
            return true
        }
        storeMissingKeys(key)
        showRecovered(missing.filter { it.accountIndex == null }.map { it.id })
        readAll()
        return true
    }

    suspend fun fillWithoutPrompt() = withContext(Dispatchers.IO) {
        if (!DebugEndpoints.noAuthVault) return@withContext
        afterNoAuthCheckForTest?.invoke()
        val restoring = accounts.readOrUnavailable { accounts.wallets.pendingRecovery() }?.map { it.id } ?: return@withContext
        auth.gate.noAuthKey()?.use { storeMissingKeys(it) }
        showRecovered(restoring)
        readAll()
    }
}
