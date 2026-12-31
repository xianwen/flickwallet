package app.flickwallet.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import app.flickwallet.data.eth.ScannedAccount
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletGroup
import app.flickwallet.data.sync.SyncEngine

internal class ImportScan(
    private val accounts: AccountSession,
    private val syncOf: () -> SyncEngine,
    private val pool: AccountPool,
) {
    data class Found(val count: Int, val seq: Long)

    private val _found = MutableStateFlow<Found?>(null)
    val found: StateFlow<Found?> = _found
    private var seq = 0L

    private val lock = Mutex()

    @Volatile internal var scanner: (suspend (List<String>) -> List<ScannedAccount>)? = null

    private val removing = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    private val notStored = java.util.concurrent.ConcurrentHashMap<Long, Int>()

    fun noteRemoval(groupId: Long) {
        removing += groupId
    }

    @Volatile internal var addHook: (suspend (Int) -> Unit)? = null

    fun dismissFound() {
        _found.value = null
    }

    suspend fun runOwed(wait: Boolean = false) {
        if (wait) lock.lock() else if (!lock.tryLock()) return
        try {
            val owed = runCatching { accounts.groups.groups() }.getOrDefault(emptyList())
                .filter { it.scanOwed && it.id !in removing && (notStored[it.id] ?: 0) < MAX_NOT_STORED }
            owed.forEach { scan(it) }
        } finally {
            lock.unlock()
        }
    }

    suspend fun runForAccount(accountId: Long) {
        lock.lock()
        try {
            var groupId = accounts._walletList.value.firstOrNull { it.id == accountId }?.groupId
            if (groupId == null) {
                try {
                    accounts.regroup()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("FlickImport", "import: regroup failed again (${e.javaClass.simpleName})")
                }
                groupId = try {
                    accounts.groups.groups().firstOrNull { g -> accounts.groups.accounts(g.id).any { it.id == accountId } }?.id
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("FlickImport", "import: wallet of the account not read (${e.javaClass.simpleName})")
                    null
                }
            }
            try {
                accounts.groups.markOwed(accountId, scan = true)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("FlickImport", "import: scan still not marked owed (${e.javaClass.simpleName})")
            }
            if (groupId == null) return
            runCatching { accounts.groups.groups() }.getOrDefault(emptyList()).firstOrNull { it.id == groupId }?.let { scan(it) }
        } finally {
            lock.unlock()
        }
    }

    private suspend fun scan(g: WalletGroup) {
        if (g.id in removing) return
        val addresses = accounts.groups.ethAddresses(g.id, INDEXES)
        val indexes = INDEXES.filter { it in addresses }
        if (indexes.size != INDEXES.size) return
        val scanned = try {
            val list = indexes.map { addresses.getValue(it) }
            scanner?.invoke(list) ?: syncOf().scanAccounts(list)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("FlickImport", "import scan: not read (${e.javaClass.simpleName}); stays owed")
            return
        }
        if (scanned.size != indexes.size || scanned.any { !it.complete }) return
        val funded = scanned.filter { it.used }.map { indexes[it.index] }
        val wanted = funded.maxOrNull()?.let { (0..it).toList() }.orEmpty()
        val added = try {
            val h: Map<Int?, WalletEntry> = accounts.groups.accounts(g.id).associateBy { it.accountIndex }
            var stopped = false
            val a = LinkedHashMap<Int, Long>()
            for (i in wanted.filter { it !in h }) {
                if (g.id in removing) {
                    stopped = true
                    break
                }
                addHook?.invoke(i)
                val id = pool.addIndex(g.id, i) ?: break
                a[i] = id
            }
            if (stopped) {
                if (a.isNotEmpty()) _found.value = Found(a.size, ++seq)
                return
            }
            val missing = wanted.filter { it !in h && it !in a }
            if (missing.isEmpty()) {
                g.groupAddress?.let { p -> accounts.wallets.saveScan(p, funded) }
                accounts.groups.markScanned(g.id)
                notStored.remove(g.id)
            } else {
                notStored.merge(g.id, 1) { x, y -> x + y }
                android.util.Log.w("FlickImport", "import scan: ${missing.size} account(s) not added; stays owed")
            }
            a
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            notStored.merge(g.id, 1) { x, y -> x + y }
            android.util.Log.w("FlickImport", "import scan: not stored (${e.javaClass.simpleName}); stays owed")
            return
        }
        val more = added.size
        if (more > 0) _found.value = Found(more, ++seq)
    }

    companion object {
        const val MAX_NOT_STORED = 3

        val INDEXES = (0..4).toList()
    }
}
