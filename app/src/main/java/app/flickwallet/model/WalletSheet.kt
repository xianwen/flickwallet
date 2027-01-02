package app.flickwallet.model

import androidx.core.content.edit
import app.flickwallet.R
import android.content.SharedPreferences
import java.math.BigInteger
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.price.PricePair
import app.flickwallet.data.store.PriceRow
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletTotals

import app.flickwallet.data.store.WalletGroup
import app.flickwallet.ui.shortAddress as uiShortAddress
object ActiveWallet {
    private const val ACTIVE = "active_wallet"
    private const val PREVIOUS = "previous_wallet"

    fun read(p: SharedPreferences): Long = p.getLong(ACTIVE, 1L)

    fun previous(p: SharedPreferences): Long? = p.getLong(PREVIOUS, 0L).takeIf { it > 0 }

    fun write(p: SharedPreferences, active: Long, previous: Long?) {
        p.edit {
            putLong(ACTIVE, active)
            if (previous != null) putLong(PREVIOUS, previous) else remove(PREVIOUS)
        }
    }
}

object WalletSheet {
    const val EXPANDED_FROM = 6

    fun opensExpanded(walletCount: Int): Boolean = walletCount >= EXPANDED_FROM

    fun rows(
        list: List<WalletEntry>,
        activeId: Long?,
        totals: Map<Long, WalletTotals>,
        prices: Map<PricePair, PriceRow?>,
        net: EthNetwork,
        nowMs: Long,
    ): List<SheetRow> = list.filter { it.saved }.map { e ->
        val t = totals[e.id]
        val view = t?.takeIf { it.balances.isNotEmpty() }?.let { HomeFormat.build(AssetId.all(net), it.balances, prices, it.inFlight, net.showUsd, nowMs, usdSymbol = UsdText.symbol, words = AppFormatWords.current) }
        SheetRow(
            id = e.id,
            name = GeneratedNames.of(e).name,
            shortAddress = uiShortAddress(e.address ?: e.target?.value ?: e.btcAddress.orEmpty()),
            total = view?.total,
            pending = t?.let { pending(it) },
            active = e.id == activeId,
            groupId = e.groupId,
            zero = t != null && t.balances.isNotEmpty() && t.balances.values.all { it.units.signum() == 0 },
            sending = t?.inFlight?.isNotEmpty() == true,
        )
    }

    fun order(list: List<WalletEntry>, keep: Long? = null, withHidden: Boolean = false): List<WalletEntry> {
        val usable = list.filter { it.saved && (withHidden || !it.hidden || it.id == keep) }
        val groupAt = HashMap<Long, Long>()
        list.forEach { e -> e.groupId?.let { g -> groupAt[g] = e.groupPosition ?: minOf(groupAt[g] ?: Long.MAX_VALUE, e.position) } }
        return usable.sortedWith(compareBy<WalletEntry>({ e -> e.groupId?.let { groupAt[it] } ?: e.position }, { it.groupId ?: -it.id }, { it.position }, { it.id }))
    }

    fun walletOrder(items: List<EditItem>): List<Long> = items.filterIsInstance<EditItem.Header>().map { it.groupId }

    fun walletBlocks(items: List<EditItem>): List<Pair<Long?, List<EditItem>>> {
        val out = ArrayList<Pair<Long?, MutableList<EditItem>>>()
        for (item in items) {
            if (item is EditItem.Header || out.isEmpty()) out += ((item as? EditItem.Header)?.groupId) to mutableListOf<EditItem>()
            out.last().second += item
        }
        return out
    }

    fun <T> arrange(blocks: List<Pair<Long?, T>>, ids: List<Long>): List<Pair<Long?, T>> {
        val byId = blocks.filter { it.first != null }.associateBy { it.first }
        val named = ids.mapNotNull { byId[it] }
        return named + blocks.filter { it !in named }
    }

    fun switchTarget(list: List<WalletEntry>, leaving: Long, previous: Long?): WalletEntry? {
        val shown = order(list).filter { it.id != leaving }
        shown.firstOrNull { it.id == previous }?.let { return it }
        val all = order(list, keep = leaving)
        val at = all.indexOfFirst { it.id == leaving }
        val group = all.getOrNull(at)?.groupId
        if (at >= 0 && group != null) {
            all.subList(0, at).lastOrNull { it.groupId == group }?.let { return it }
            all.subList(at + 1, all.size).firstOrNull { it.groupId == group }?.let { return it }
        }
        return shown.firstOrNull()
    }

    sealed interface Item {
        val key: String

        data class Header(val groupId: Long, val name: String, val watch: Boolean = false) : Item { override val key get() = "h$groupId" }

        data class Account(val row: SheetRow, val walletName: String, val shown: String = row.name) : Item { override val key get() = "a${row.id}" }
    }

    fun items(rows: List<SheetRow>, list: List<WalletEntry>, groups: List<WalletGroup>): List<Item> {
        val ordered = order(list)
        val rowOf = rows.associateBy { it.id }
        val names = groups.associate { it.id to GeneratedNames.of(it).name }
        val headers = groups.size >= 2
        val shownNames = AccountNames.Names(list, groups)
        val entryOf = list.associateBy { it.id }
        val out = ArrayList<Item>()
        for (g in ordered.map { it.groupId }.distinct()) {
            val walletName = g?.let { names[it] } ?: ""
            if (headers && g != null) out += Item.Header(g, walletName, watch = groups.any { it.id == g && it.watch })
            val shown = ordered.filter { it.groupId == g }.mapNotNull { rowOf[it.id] }
            shown.forEach { r -> out += Item.Account(r, walletName, entryOf[r.id]?.let(shownNames::of) ?: r.name) }
        }
        return out
    }

    enum class Action { SHOW, HIDE, REMOVE }

    sealed interface EditItem {
        val key: String

        data class Header(val groupId: Long, val name: String) : EditItem { override val key get() = "h$groupId" }

        data class Account(val row: SheetRow, val walletName: String, val hidden: Boolean, val keysOk: Boolean, val action: Action?) : EditItem {
            override val key get() = "a${row.id}"
        }

        data class AddAccount(val groupId: Long, val walletName: String) : EditItem { override val key get() = "+$groupId" }
    }

    fun editItems(rows: List<SheetRow>, list: List<WalletEntry>, groups: List<WalletGroup>, removable: Set<Long>): List<EditItem> {
        val ordered = order(list, withHidden = true)
        val rowOf = rows.associateBy { it.id }
        val names = groups.associate { it.id to GeneratedNames.of(it).name }
        val out = ArrayList<EditItem>()
        for (g in ordered.map { it.groupId }.distinct()) {
            val members = ordered.filter { it.groupId == g }
            val walletName = g?.let { names[it] } ?: ""
            if (g != null) out += EditItem.Header(g, walletName)
            val shownCount = members.count { !it.hidden }
            val last = members.mapNotNull { it.accountIndex }.maxOrNull()
            for (e in members) {
                val r = rowOf[e.id] ?: continue
                val action = when {
                    e.hidden -> Action.SHOW
                    r.sending || shownCount <= 1 -> null
                    e.id in removable && e.accountIndex != null && e.accountIndex == last -> Action.REMOVE
                    else -> Action.HIDE
                }
                out += EditItem.Account(r, walletName, e.hidden, keysOk = !e.keyMismatch, action = action)
            }
            if (g != null && members.none { it.watch }) out += EditItem.AddAccount(g, walletName)
        }
        return out
    }

    fun opensExpandedFor(list: List<WalletEntry>): Boolean = opensExpanded(order(list).size)

    fun pending(t: WalletTotals): String? {
        val parts = HomeFormat.inFlight(t.inFlight).flatMap { (asset, p) ->
            val (sending, unseen) = p
            buildList {
                if (sending.signum() > 0) add(AppText(R.string.pending_sending, Money.amountWithUnit(sending, asset)))
                if (unseen > BigInteger.ZERO) add(AppText(R.string.pending_no_answer, Money.amountWithUnit(unseen, asset)))
            }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(", ")
    }
}
