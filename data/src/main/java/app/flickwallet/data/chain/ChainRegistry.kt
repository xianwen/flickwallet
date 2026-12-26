package app.flickwallet.data.chain

import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import app.flickwallet.observation.RefreshView
import app.flickwallet.data.live.CheckedStore
import app.flickwallet.data.sync.PassRegistration
import app.flickwallet.core.ChainKey
import app.flickwallet.core.ChainKind
import app.flickwallet.data.history.HistoryBackfill
import app.flickwallet.data.history.PagedHistory
import app.flickwallet.data.store.WalletRepository
import app.flickwallet.data.sync.ChainSync
import app.flickwallet.data.sync.ChainLifecycle
import app.flickwallet.data.sync.ReadResult
import app.flickwallet.data.sync.SyncWallet
import app.flickwallet.data.sync.TapResult

import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.sync.MailboxChain
import app.flickwallet.data.sync.ReadMailbox
fun interface ChainKeyStore {
    suspend fun key(walletId: Long): ChainKey?
}

fun interface HistoryFactory {
    fun backfill(repo: WalletRepository, address: String): HistoryBackfill
}

class ChainRuntime(
    val kind: ChainKind,
    val lifecycle: ChainLifecycle,
    val keys: ChainKeyStore,
    val history: HistoryFactory? = null,
    val paged: PagedHistory? = null,
) {
    suspend fun refresh(walletId: Long, manual: Boolean = true): Boolean =
        (lifecycle as? ChainSync)?.refresh(walletId, manual) ?: false
}

class ChainRegistry(private val chains: Map<ChainKind, Entry>) {
    class Entry(val runtime: Lazy<ChainRuntime>, val made: () -> Boolean = { runtime.isInitialized() }, val wanted: () -> Boolean = { true })

    private fun live(e: Entry) = e.made() || e.wanted()

    operator fun get(kind: ChainKind): ChainRuntime = chains.getValue(kind).runtime.value

    val kinds: List<ChainKind> get() = chains.keys.toList()

    fun started(): List<ChainRuntime> = chains.values.filter { it.made() }.map { it.runtime.value }

    fun pagedStarted(): List<Triple<ChainKind, PagedHistory, suspend () -> Unit>> = started().mapNotNull { r -> r.paged?.let { Triple(r.kind, it, r.lifecycle::awaitIdle) } }

    fun order(kind: ChainKind, id: Long) = (startedOrNull(kind)?.lifecycle as? MailboxChain)?.authority(id)

    fun startedOrNull(kind: ChainKind): ChainRuntime? = chains[kind]?.takeIf { it.made() }?.runtime?.value

    fun setWallets(list: List<SyncWallet>, visible: Long?, build: Boolean = true) =
        kinds.filter { chains.getValue(it).let { e -> if (build) live(e) else e.made() } }.forEach { k ->
        get(k).lifecycle.setWallets(list)
        get(k).lifecycle.setVisible(visible)
    }

    private fun liveExcept(skip: ChainKind?): List<ChainRuntime> = kinds.filter { it != skip && live(chains.getValue(it)) }.map { get(it) }

    fun onForeground() = liveExcept(null).forEach { it.lifecycle.onForeground() }

    fun onBackground() = started().forEach { it.lifecycle.onBackground() }

    fun stop() = started().forEach { it.lifecycle.stop() }

    suspend fun awaitIdle() = started().forEach { r ->
        try {
            r.lifecycle.awaitIdle()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    suspend fun wipe() {
        started().forEach { it.lifecycle.setWallets(emptyList()) }
        stop()
        awaitIdle()
    }

    suspend fun refresh(walletId: Long, manual: Boolean = true) = kotlinx.coroutines.coroutineScope {
        liveExcept(null).forEach { r -> launch { runCatching { r.refresh(walletId, manual) } } }
    }

    class Registration private constructor(private val result: TapResult<ChainKind>) {
        val walletId get() = result.walletId
        val id get() = result.intent.id
        fun remaining() = result.intent.remaining()
        suspend fun await(kind: ChainKind) = result.await(kind)

        suspend fun <T : RefreshView<T>> settle(
            lock: Any, marks: MutableStateFlow<T>, prices: Job, chains: Job, holdMs: Long,
            checked: CheckedStore, history: suspend () -> Boolean, requests: PassRegistration<Registration>, removed: () -> Boolean,
            after: ChainKind, record: (ChainKind, Boolean) -> Unit,
        ) = result.settle(
            lock, marks, prices, chains, holdMs, checked.shown, history,
            { requests.owns(walletId, this) }, removed, { requests.forget(walletId) }, after, record,
        )

        internal companion object {
            fun reserve(boxes: Map<ChainKind, ReadMailbox>, walletId: Long, clock: Clock, boundMs: Long) =
                Registration(TapResult.register(boxes, walletId, clock, boundMs))
        }
    }

    fun reserveTap(walletId: Long, clock: Clock, boundMs: Long): Registration {
        val boxes = started().mapNotNull { r -> (r.lifecycle as? MailboxChain)?.let { r.kind to it.mailbox } }.toMap()
        return Registration.reserve(boxes, walletId, clock, boundMs)
    }

    suspend fun refreshEach(registered: Registration, skip: ChainKind? = null, onResult: (ChainKind, Boolean) -> Unit) =
        dispatch(registered.walletId, true, skip, registered, onResult)

    suspend fun refreshEach(walletId: Long, manual: Boolean = true, skip: ChainKind? = null, onResult: (ChainKind, Boolean) -> Unit) =
        dispatch(walletId, manual, skip, null, onResult)

    private suspend fun dispatch(
        walletId: Long,
        manual: Boolean = true,
        skip: ChainKind? = null,
        registered: Registration? = null,
        onResult: (ChainKind, Boolean) -> Unit,
    ) = kotlinx.coroutines.coroutineScope {
        liveExcept(skip).forEach { r ->
            launch {
                try {
                    val job = registered?.takeIf { r.lifecycle is MailboxChain }
                    if (job == null) (r.lifecycle as? ChainSync)?.refresh(walletId, manual) { ok -> onResult(r.kind, ok) }
                    else {
                        val result = job.await(r.kind)
                        if (result != ReadResult.SKIPPED) onResult(r.kind, result == ReadResult.SUCCESS)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    onResult(r.kind, false)
                }
            }
        }
    }

    suspend fun readAll() = kotlinx.coroutines.coroutineScope {
        liveExcept(null).forEach { r -> launch { runCatching { r.lifecycle.runBackgroundOnce(skipRecent = false) } } }
    }

    fun onNetworkBack() = started().forEach { it.lifecycle.onNetworkBack() }

    suspend fun runBackgroundOnce() {
        var first: Exception? = null
        for (k in kinds) {
            if (!live(chains.getValue(k))) continue
            try {
                get(k).lifecycle.runBackgroundOnce()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (first == null) first = e
            }
        }
        first?.let { throw it }
    }
}
