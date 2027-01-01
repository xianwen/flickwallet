package app.flickwallet.model

import app.flickwallet.core.AddressBookCore
import app.flickwallet.core.ChainKind
import app.flickwallet.core.Network
import app.flickwallet.data.store.AddressBook
import app.flickwallet.data.store.BookEntry
import app.flickwallet.data.store.BookEvidence
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.WalletRepository
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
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

    private fun repo(chain: ChainKind, chainAddress: String?): WalletRepository? {
        val id = model.wallet.value?.id ?: return null
        if (chain == ChainKind.ETH) return null
        val a = chainAddress ?: return null
        return WalletRepository(store, id).also { it.address = a }
    }

    suspend fun evidence(row: TxRow, chainAddress: String?): AddressBookCore.Evidence? = withContext(Dispatchers.IO) {
        runCatching {
            if (row.asset.chain == ChainKind.ETH) model.repo.bookEvidence(row.id, network)
            else repo(row.asset.chain, chainAddress)?.bookEvidence(row.id, network)
        }.getOrNull()
    }

    sealed interface DetailOffer {
        data object None : DetailOffer
        data class Save(val address: String) : DetailOffer
        data class Saved(val entry: BookEntry) : DetailOffer
    }

    suspend fun detailOffer(row: TxRow, chainAddress: String?): DetailOffer {
        val g = groupId() ?: return DetailOffer.None
        val e = evidence(row, chainAddress) ?: return DetailOffer.None
        val d = AddressBookCore.saveFromPayment(e) as? AddressBookCore.Decision.Allowed ?: return DetailOffer.None
        val saved = withContext(Dispatchers.IO) { book.find(g, e.chain, e.network, d.display) }
        return if (saved != null) DetailOffer.Saved(saved) else DetailOffer.Save(d.display)
    }

    suspend fun saveManual(chain: ChainKind, address: String, name: String, lookAlikeSeen: Boolean): AddressBook.Saved? {
        val g = groupId() ?: return null
        return withContext(Dispatchers.IO) { book.saveManual(g, chain, network, address, name, lookAlikeSeen) }
    }

    suspend fun saveFromPayment(row: TxRow, chainAddress: String?, shown: String, name: String, lookAlikeSeen: Boolean): AddressBook.Saved? {
        val g = groupId() ?: return null
        val e = evidence(row, chainAddress)
        return withContext(Dispatchers.IO) { book.saveFromPayment(g, e, BookEvidence.key(row), shown, name, lookAlikeSeen) }
    }

    suspend fun rename(id: Long, name: String) = withContext(Dispatchers.IO) { book.rename(id, name) }
    suspend fun delete(id: Long) = withContext(Dispatchers.IO) { book.delete(id) }

    suspend fun recheck(chain: ChainKind, chainAddress: String?) {
        val g = groupId() ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                book.recheck(g, chain, network) { key ->
                    if (chain == ChainKind.ETH) model.repo.bookEvidenceByKey(key, network) else repo(chain, chainAddress)?.bookEvidenceByKey(key, network)
                }
            }
        }
    }
}
