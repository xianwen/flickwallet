package app.flickwallet.data.store

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import app.flickwallet.core.AddressBookCore
import app.flickwallet.core.AddressBookCore.Decision
import app.flickwallet.core.AddressBookCore.Evidence
import app.flickwallet.core.ChainKind
import app.flickwallet.core.Network
import app.flickwallet.data.btc.BtcLedger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

data class BookEntry(
    val id: Long,
    val groupId: Long,
    val chain: ChainKind,
    val network: Network,
    val address: String,
    val identity: String,
    val name: String,
    val source: Source,
    val paymentKey: String?,
    val proven: Boolean,
    val createdAt: Long,
) {
    enum class Source { MANUAL, PAYMENT }

    val selectable: Boolean get() = source == Source.MANUAL || proven
}

object BookEvidence {
    fun of(row: TxRow, ownSend: Boolean, signerIsWallet: Boolean, network: Network, own: List<String>): Evidence {
        val chain = row.asset.chain
        val signer = when {
            chain == ChainKind.BTC -> if (row.signedHere) AddressBookCore.Signer.SIGNED_HERE else AddressBookCore.Signer.WALLET
            ownSend -> AddressBookCore.Signer.SIGNED_HERE
            row.txSender == null -> AddressBookCore.Signer.UNKNOWN
            signerIsWallet -> AddressBookCore.Signer.WALLET
            else -> AddressBookCore.Signer.OTHER
        }
        val kind = when {
            row.logIndex <= -10L -> AddressBookCore.Kind.INTERNAL
            row.counterparty == BtcLedger.DATA_OUTPUT -> AddressBookCore.Kind.DATA
            row.counterparty.isNullOrEmpty() -> AddressBookCore.Kind.PLACEHOLDER
            chain == ChainKind.BTC && !row.signedHere -> AddressBookCore.Kind.PLACEHOLDER
            else -> AddressBookCore.Kind.TRANSFER
        }
        return Evidence(
            chain = chain,
            network = network,
            direction = if (row.direction == Direction.OUT) AddressBookCore.Direction.OUT else AddressBookCore.Direction.IN,
            status = status(row.status),
            amount = row.amount.toString(),
            signer = signer,
            kind = kind,
            destinations = listOfNotNull(row.counterparty?.takeIf { kind == AddressBookCore.Kind.TRANSFER }),
            ownAddresses = own,
        )
    }

    fun status(s: TxStatus): AddressBookCore.Status = when (s) {
        TxStatus.SIGNED -> AddressBookCore.Status.SIGNED
        TxStatus.PENDING -> AddressBookCore.Status.PENDING
        TxStatus.UNSEEN -> AddressBookCore.Status.UNSEEN
        TxStatus.CONFIRMED -> AddressBookCore.Status.CONFIRMED
        TxStatus.FINAL -> AddressBookCore.Status.FINAL
        TxStatus.REJECTED, TxStatus.DROPPED, TxStatus.EXPIRED -> AddressBookCore.Status.REJECTED
        TxStatus.FAILED -> AddressBookCore.Status.FAILED
        TxStatus.SUPERSEDED -> AddressBookCore.Status.SUPERSEDED
        TxStatus.REPLACED -> AddressBookCore.Status.REPLACED
    }

    fun key(row: TxRow): String = "${row.asset.name}:${row.hash}:${row.logIndex}"
}

class AddressBook(private val store: Store, private val now: () -> Long) {
    sealed interface Saved {
        data class Added(val entry: BookEntry) : Saved

        data class Existing(val entry: BookEntry) : Saved

        data class LookAlike(val entry: BookEntry, val differing: List<Int>) : Saved

        data class BadAddress(val check: AddressBookCore.Address) : Saved
        data class BadName(val check: AddressBookCore.Name) : Saved

        data class PaymentNoLongerConfirms(val reason: AddressBookCore.Refusal?) : Saved
    }

    fun observe(groupId: Long, chain: ChainKind, network: Network): Flow<List<BookEntry>> =
        store.observe(setOf(Table.ADDRESS_BOOK)) { db -> read(db, groupId, chain, network) }

    suspend fun entries(groupId: Long, chain: ChainKind, network: Network): List<BookEntry> =
        store.read { db -> read(db, groupId, chain, network) }

    data class Detail(val name: String? = null, val saveAddress: String? = null)

    fun detail(repo: WalletRepository, groupId: Long, network: Network, row: TxRow, shown: String): Flow<Detail> {
        val chain = row.asset.chain
        val identity = (AddressBookCore.checkAddress(chain, network, shown) as? AddressBookCore.Address.Valid)?.identity
            ?: return kotlinx.coroutines.flow.flowOf(Detail())
        val tables = if (chain == ChainKind.BTC) setOf(Table.ADDRESS_BOOK, Table.BTC_SCAN, Table.WALLET)
            else setOf(Table.ADDRESS_BOOK)
        return store.observe(tables, repo.walletId) { db ->
            val entry = db.rawQuery(
                "SELECT * FROM address_book WHERE group_id = ? AND chain = ? AND network = ? AND identity = ?",
                arrayOf(groupId.toString(), chain.name, network.name, identity),
            ).use { it.entries().firstOrNull() }
            val proof = if (entry == null && row.direction == Direction.OUT)
                repo.bookEvidence(db, row.id, network, row) else null
            entry to proof
        }.map { (entry, proof) ->
            val allowed = proof?.takeIf { it.ownAddresses.isNotEmpty() }
                ?.let { AddressBookCore.saveFromPayment(it) as? Decision.Allowed }
            Detail(entry?.takeIf { it.selectable }?.name, allowed?.takeIf { it.identity == identity }?.display)
        }.distinctUntilChanged()
    }

    suspend fun find(groupId: Long, chain: ChainKind, network: Network, address: String): BookEntry? {
        val id = (AddressBookCore.checkAddress(chain, network, address) as? AddressBookCore.Address.Valid)?.identity ?: return null
        return entries(groupId, chain, network).firstOrNull { it.identity == id }
    }

    suspend fun saveManual(groupId: Long, chain: ChainKind, network: Network, address: String, name: String, lookAlikeSeen: Boolean = false): Saved {
        val a = AddressBookCore.checkAddress(chain, network, address) as? AddressBookCore.Address.Valid
            ?: return Saved.BadAddress(AddressBookCore.checkAddress(chain, network, address))
        val n = AddressBookCore.checkName(name) as? AddressBookCore.Name.Valid ?: return Saved.BadName(AddressBookCore.checkName(name))
        return store.write(setOf(Table.ADDRESS_BOOK)) { db ->
            val saved = read(db, groupId, chain, network)
            when (val m = AddressBookCore.match(chain, a.display, saved.map { it.address })) {
                is AddressBookCore.Match.Same -> {
                    val e = saved[m.index]
                    if (e.selectable) return@write Saved.Existing(e)
                    db.update("address_book", ContentValues().apply { put("source", "manual"); putNull("payment_key"); put("proven", 1); put("updated_at", now()) }, "id = ${e.id}", null)
                    Saved.Existing(readOne(db, e.id) ?: e)
                }
                is AddressBookCore.Match.LookAlike -> if (!lookAlikeSeen) Saved.LookAlike(saved[m.index], m.differing) else insert(db, groupId, chain, network, a, n.name, null)
                AddressBookCore.Match.New -> insert(db, groupId, chain, network, a, n.name, null)
            }
        }
    }

    suspend fun saveFromPayment(groupId: Long, evidence: Evidence?, paymentKey: String, shownAddress: String, name: String, lookAlikeSeen: Boolean = false): Saved {
        val n = AddressBookCore.checkName(name) as? AddressBookCore.Name.Valid ?: return Saved.BadName(AddressBookCore.checkName(name))
        if (evidence == null) return Saved.PaymentNoLongerConfirms(null)
        val d = AddressBookCore.saveFromPayment(evidence)
        if (d is Decision.Refused) return Saved.PaymentNoLongerConfirms(d.reason)
        d as Decision.Allowed
        val shown = AddressBookCore.checkAddress(evidence.chain, evidence.network, shownAddress) as? AddressBookCore.Address.Valid
        if (shown?.identity != d.identity) return Saved.PaymentNoLongerConfirms(null)
        return store.write(setOf(Table.ADDRESS_BOOK)) { db ->
            val saved = read(db, groupId, evidence.chain, evidence.network)
            when (val m = AddressBookCore.match(evidence.chain, d.display, saved.map { it.address })) {
                is AddressBookCore.Match.Same -> Saved.Existing(saved[m.index])
                is AddressBookCore.Match.LookAlike -> if (!lookAlikeSeen) Saved.LookAlike(saved[m.index], m.differing)
                    else insert(db, groupId, evidence.chain, evidence.network, AddressBookCore.Address.Valid(d.display, d.identity), n.name, paymentKey)
                AddressBookCore.Match.New -> insert(db, groupId, evidence.chain, evidence.network, AddressBookCore.Address.Valid(d.display, d.identity), n.name, paymentKey)
            }
        }
    }

    suspend fun rename(id: Long, name: String): AddressBookCore.Name {
        val n = AddressBookCore.checkName(name)
        if (n is AddressBookCore.Name.Valid) {
            store.write(setOf(Table.ADDRESS_BOOK)) { db -> db.update("address_book", ContentValues().apply { put("name", n.name); put("updated_at", now()) }, "id = $id", null) }
        }
        return n
    }

    suspend fun delete(id: Long) = store.write(setOf(Table.ADDRESS_BOOK)) { db -> db.delete("address_book", "id = $id", null) }

    suspend fun recheck(groupId: Long, chain: ChainKind, network: Network, evidenceFor: suspend (String) -> Evidence?): Int {
        val payments = entries(groupId, chain, network).filter { it.source == BookEntry.Source.PAYMENT && it.paymentKey != null }
        val changes = payments.mapNotNull { e ->
            val ok = AddressBookCore.stillProves(e.identity, evidenceFor(e.paymentKey!!))
            if (ok != e.proven) e.id to ok else null
        }
        if (changes.isEmpty()) return 0
        store.write(setOf(Table.ADDRESS_BOOK)) { db ->
            for ((id, ok) in changes) {
                db.update("address_book", ContentValues().apply { put("proven", if (ok) 1 else 0); put("updated_at", now()) }, "id = $id AND source = 'payment'", null)
            }
        }
        return changes.size
    }

    private fun insert(db: SQLiteDatabase, groupId: Long, chain: ChainKind, network: Network, a: AddressBookCore.Address.Valid, name: String, paymentKey: String?): Saved {
        val t = now()
        val id = db.insertOrThrow("address_book", null, ContentValues().apply {
            put("group_id", groupId)
            put("chain", chain.name)
            put("network", network.name)
            put("address", a.display)
            put("identity", a.identity)
            put("name", name)
            put("source", if (paymentKey == null) "manual" else "payment")
            if (paymentKey == null) putNull("payment_key") else put("payment_key", paymentKey)
            put("proven", 1)
            put("created_at", t)
            put("updated_at", t)
        })
        return Saved.Added(readOne(db, id) ?: error("address book row $id vanished"))
    }

    private fun read(db: SQLiteDatabase, groupId: Long, chain: ChainKind, network: Network): List<BookEntry> =
        db.rawQuery(
            "SELECT * FROM address_book WHERE group_id = ? AND chain = ? AND network = ? ORDER BY name COLLATE NOCASE, id",
            arrayOf(groupId.toString(), chain.name, network.name),
        ).use { c -> c.entries() }

    private fun readOne(db: SQLiteDatabase, id: Long): BookEntry? =
        db.rawQuery("SELECT * FROM address_book WHERE id = $id", null).use { c -> c.entries().firstOrNull() }

    private fun Cursor.entries(): List<BookEntry> = buildList {
        val ix = { n: String -> getColumnIndexOrThrow(n) }
        while (moveToNext()) {
            val chain = ChainKind.entries.firstOrNull { it.name == getString(ix("chain")) } ?: continue
            val network = Network.entries.firstOrNull { it.name == getString(ix("network")) } ?: continue
            val source = when (getString(ix("source"))) {
                "manual" -> BookEntry.Source.MANUAL
                "payment" -> BookEntry.Source.PAYMENT
                else -> continue
            }
            add(
                BookEntry(
                    id = getLong(ix("id")),
                    groupId = getLong(ix("group_id")),
                    chain = chain,
                    network = network,
                    address = getString(ix("address")),
                    identity = getString(ix("identity")),
                    name = getString(ix("name")),
                    source = source,
                    paymentKey = if (isNull(ix("payment_key"))) null else getString(ix("payment_key")),
                    proven = getInt(ix("proven")) == 1,
                    createdAt = getLong(ix("created_at")),
                ),
            )
        }
    }
}
