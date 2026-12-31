package app.flickwallet.model

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import app.flickwallet.core.ChainKind
import app.flickwallet.data.store.Store

import app.flickwallet.data.store.WalletRepository
internal class KeyedChain(
    private val scope: CoroutineScope,
    private val accounts: AccountSession,
    private val kind: ChainKind,
    private val store: () -> Store,
) {
    @Volatile var hasKeys = false
        private set

    @Volatile var onKeys: () -> Unit = {}

    fun start() {
        if (hasKeys) return
        scope.launch(Dispatchers.IO) { if (runCatching { accounts.groups.hasChainKeys(kind) }.getOrDefault(false)) keysStored() }
    }

    fun keysStored() {
        hasKeys = true
        keysVersion.value++
        onKeys()
    }

    private val keysVersion = kotlinx.coroutines.flow.MutableStateFlow(0)

    private data class AddressRead(val ids: Set<Long>, val addresses: Map<Long, String>)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val addressRead: kotlinx.coroutines.flow.StateFlow<AddressRead?> by lazy {
        kotlinx.coroutines.flow.combine(accounts.walletList, keysVersion) { l, _ -> l.map { it.id } }
            .mapLatest { ids -> AddressRead(ids.toSet(), ids.mapNotNull { id -> runCatching { accounts.groups.keys(id)[kind]?.address }.getOrNull()?.let { id to it } }.toMap()) }
            .flowOn(Dispatchers.IO)
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    }

    val addresses: kotlinx.coroutines.flow.StateFlow<Map<Long, String>> by lazy {
        addressRead.map { it?.addresses.orEmpty() }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptyMap())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun inputsOf(id: Long): kotlinx.coroutines.flow.Flow<ChainInputs> =
        addressRead.filter { it != null && id in it.ids }.map { it!!.addresses[id] }.distinctUntilChanged().flatMapLatest { a ->
            if (a == null) {
                kotlinx.coroutines.flow.flowOf(ChainInputs.none(kind))
            } else {
                val r = WalletRepository(store(), id).also { it.address = a }
                kotlinx.coroutines.flow.combine(r.observeBalances(), r.observeActivityRows()) { b, act ->
                    ChainInputs(
                        kind, a, b.filterKeys { it.chain == kind }, act.rows.filter { it.asset.chain == kind },
                        act.hidden.map { it.row }.filter { it.asset.chain == kind },
                        notSpam = act.hidden.filter { !it.reason.spam }.mapTo(HashSet()) { it.row.id },
                    )
                }
            }
        }
}
