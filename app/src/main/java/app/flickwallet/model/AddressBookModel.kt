package app.flickwallet.model

import app.flickwallet.core.AddressBookCore
import app.flickwallet.core.ChainKind
import app.flickwallet.core.Network
import app.flickwallet.data.store.AddressBook
import app.flickwallet.data.store.BookEntry
import app.flickwallet.data.store.BookEvidence
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletRepository
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class AddressBookModel(private val model: AppModel, private val store: Store) {
    private val book by lazy { AddressBook(store) { SessionClock.nowMs() } }

    val network: Network get() = model.coreNetwork

    var picked: BookEntry? by androidx.compose.runtime.mutableStateOf(null)

    fun pickedFor(chain: ChainKind, to: String): BookEntry? = picked?.takeIf { p ->
        p.chain == chain && p.network == network &&
            (AddressBookCore.checkAddress(chain, network, to) as? AddressBookCore.Address.Valid)?.identity == p.identity
    }

    private fun activeEntry() = model.wallet.value?.id?.let { id -> model.walletList.value.firstOrNull { it.id == id } }

    fun chainAddress(chain: ChainKind): String? {
        val id = model.wallet.value?.id ?: return null
        return when (chain) {
            ChainKind.ETH -> null
            ChainKind.BNB -> activeEntry()?.address
            ChainKind.BTC -> activeEntry()?.btcAddress
            ChainKind.TRON -> model.tronAddresses.value[id]
            ChainKind.SOLANA -> model.solanaAddresses.value[id]
        }
    }

    fun groupId(): Long? = activeEntry()?.groupId

    fun observe(chain: ChainKind): Flow<List<BookEntry>> = groupId()?.let { book.observe(it, chain, network) } ?: emptyFlow()

    private fun repo(id: Long?, chainAddress: String?): WalletRepository? {
        if (id == null) return null
        val a = chainAddress ?: return null
        return WalletRepository(store, id).also { it.address = a }
    }

    data class Account(val id: Long, val generation: Long, val group: Long, val address: String, val network: Network)

    internal fun account(
        chain: ChainKind,
        wallet: WalletInfo? = model.wallet.value,
        entries: List<WalletEntry> = model.walletList.value,
        addresses: Map<Long, String> = when (chain) {
            ChainKind.TRON -> model.tronAddresses.value
            ChainKind.SOLANA -> model.solanaAddresses.value
            else -> emptyMap()
        },
    ): Account? {
        wallet ?: return null
        val entry = entries.firstOrNull { it.id == wallet.id && it.gen == wallet.gen } ?: return null
        val address = when (chain) {
            ChainKind.ETH, ChainKind.BNB -> entry.address
            ChainKind.BTC -> entry.btcAddress
            ChainKind.TRON, ChainKind.SOLANA -> addresses[wallet.id]
        } ?: return null
        return Account(wallet.id, wallet.gen, entry.groupId ?: return null, address, network)
    }

    private fun Account.rows() = checkNotNull(repo(id, address))

    internal fun detail(account: Account, row: TxRow, shown: String): Flow<AddressBook.Detail> =
        book.detail(account.rows(), account.group, account.network, row, shown).retryBookReads()

    suspend fun saveManual(chain: ChainKind, address: String, name: String, lookAlikeSeen: Boolean): AddressBook.Saved? {
        val g = groupId() ?: return null
        return withContext(Dispatchers.IO) { book.saveManual(g, chain, network, address, name, lookAlikeSeen) }
    }

    internal suspend fun saveFromPayment(row: TxRow, owner: Account, shown: String, name: String, lookAlikeSeen: Boolean): AddressBook.Saved? {
        if (account(row.asset.chain) != owner) return null
        val e = try {
            owner.rows().bookEvidence(row.id, owner.network, row)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        } ?: return AddressBook.Saved.PaymentNoLongerConfirms(null)
        if (account(row.asset.chain) != owner || e.ownAddresses.isEmpty()) return null
        return book.saveFromPayment(owner.group, e, BookEvidence.key(row), shown, name, lookAlikeSeen)
    }

    suspend fun rename(id: Long, name: String) = withContext(Dispatchers.IO) { book.rename(id, name) }
    suspend fun delete(id: Long) = withContext(Dispatchers.IO) { book.delete(id) }

    suspend fun recheck(chain: ChainKind, chainAddress: String?) {
        val g = groupId() ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                book.recheck(g, chain, network) { key ->
                    if (chain == ChainKind.ETH) model.repo.bookEvidenceByKey(key, network) else repo(model.wallet.value?.id, chainAddress)?.bookEvidenceByKey(key, network)
                }
            }
        }
    }
}

internal fun Flow<AddressBook.Detail>.retryBookReads(): Flow<AddressBook.Detail> =
    retryWhen { error, attempt ->
        if (error !is Exception || error is kotlinx.coroutines.CancellationException) return@retryWhen false
        emit(AddressBook.Detail())
        delay(100L shl attempt.coerceAtMost(5).toInt())
        true
    }
