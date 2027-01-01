package app.flickwallet.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.math.BigInteger
import app.flickwallet.core.AddressCheck
import app.flickwallet.core.ChainKind
import app.flickwallet.core.FlickCore
import app.flickwallet.core.Network
import app.flickwallet.data.model.AssetId
import app.flickwallet.R

enum class AddressKind(
    val chain: ChainKind,
    val network: String,
    internal val cantGo: Int,
    internal val needs: Int,
    internal val noneOn: Int,
) {
    BITCOIN(ChainKind.BTC, "Bitcoin", R.string.send_cant_go_btc, R.string.send_needs_btc, R.string.send_none_on_btc),
    ETHEREUM(ChainKind.ETH, "Ethereum", R.string.send_cant_go_eth, R.string.send_needs_eth, R.string.send_none_on_eth),
    SOLANA(ChainKind.SOLANA, "Solana", R.string.send_cant_go_sol, R.string.send_needs_sol, R.string.send_none_on_sol),
    TRON(ChainKind.TRON, "Tron", R.string.send_cant_go_tron, R.string.send_needs_tron, R.string.send_none_on_tron),
    BNB(ChainKind.BNB, ChainKind.BNB_NAME, R.string.send_cant_go_bnb, R.string.send_needs_bnb, R.string.send_none_on_bnb),
    ;

    companion object {
        fun of(chain: ChainKind): AddressKind = entries.first { it.chain == chain }
    }
}

sealed interface AddressClass {
    data object Empty : AddressClass

    data class Valid(val kind: AddressKind, val normalized: String) : AddressClass

    data class Typo(val kind: AddressKind) : AddressClass

    data object NotAddress : AddressClass
}

data class SendRow(val asset: AssetId, val spendable: BigInteger) {
    val sendable: Boolean get() = spendable.signum() > 0
}

object SendPick {
    val NOT_ADDRESS: String get() = AppText(R.string.send_not_address)
    val ADDRESS: String get() = AppText(R.string.send_address)

    fun linkAddress(t: String): String = t.trim().let { if (it.lowercase().startsWith("bitcoin:")) it.substring(8).substringBefore('?') else it }

    fun linkAmount(t: String): String? =
        if (!t.trim().lowercase().startsWith("bitcoin:")) null else Regex("[?&]amount=([0-9.]+)").find(t)?.groupValues?.get(1)

    fun classify(text: String, network: Network): AddressClass {
        val t = linkAddress(text)
        if (t.isEmpty()) return AddressClass.Empty
        var typo: AddressKind? = null
        for (kind in AddressKind.entries) {
            val c = runCatching { check(kind, network, t) }.getOrNull() ?: continue
            when (c) {
                is AddressCheck.Valid -> return AddressClass.Valid(kind, c.normalized)
                AddressCheck.BadChecksum -> if (typo == null) typo = kind
                is AddressCheck.Invalid -> Unit
            }
        }
        return typo?.let { AddressClass.Typo(it) } ?: AddressClass.NotAddress
    }

    private fun check(kind: AddressKind, network: Network, t: String): AddressCheck = when (kind) {
        AddressKind.BITCOIN -> FlickCore.validateBtcAddress(network, t)
        AddressKind.BNB, AddressKind.ETHEREUM -> FlickCore.validateAddress(network, t)
        AddressKind.SOLANA -> FlickCore.validateAddress(ChainKind.SOLANA, network, t)
        AddressKind.TRON -> FlickCore.validateAddress(ChainKind.TRON, network, t)
    }

    fun fits(kind: AddressKind, asset: AssetId): Boolean = asset.chain == kind.chain ||
        (kind == AddressKind.ETHEREUM && asset.chain == ChainKind.BNB)

    fun placeholder(asset: AssetId?, scope: ChainKind? = null): String = when (asset?.chain ?: scope) {
        null -> ADDRESS
        ChainKind.BNB -> AppText(R.string.send_address_bnb)
        ChainKind.ETH -> AppText(R.string.send_address_eth)
        ChainKind.BTC -> AppText(R.string.send_address_btc)
        ChainKind.SOLANA -> AppText(R.string.send_address_sol)
        ChainKind.TRON -> AppText(R.string.send_address_tron)
    }

    fun cantGo(asset: AssetId, kind: AddressKind): String = AppText(kind.cantGo, asset.symbol)

    fun refused(kind: AddressKind, asset: AssetId): String =
        if (asset.chain == ChainKind.SOLANA) cantGo(asset, kind) else AppText(AddressKind.of(asset.chain).needs, asset.symbol)

    fun noneOn(asset: AssetId, kind: AddressKind): String = AppText(kind.noneOn, asset.symbol)

    fun nothingToSend(assets: List<AssetId>): String {
        if (assets == listOf(AssetId.BTC)) return AppText(R.string.send_no_bitcoin)
        val s = assets.map { it.symbol }.distinct()
        val words = if (s.size <= 1) s.joinToString() else AppText(R.string.send_list_or, s.dropLast(1).joinToString(", "), s.last())
        return AppText(R.string.send_nothing_to_send, words)
    }

    private fun listed(kind: AddressKind?, rows: List<SendRow>): AddressKind? = kind?.takeIf { k -> rows.any { fits(k, it.asset) } }

    fun shown(rows: List<SendRow>, listKind: AddressKind?): List<SendRow> =
        listed(listKind, rows)?.let { k -> rows.filter { fits(k, it.asset) } } ?: rows

    fun selectable(row: SendRow, kind: AddressKind?, rows: List<SendRow>): Boolean =
        row.sendable && listed(kind, rows).let { it == null || fits(it, row.asset) }

    fun afterAddress(c: AddressClass, asset: AssetId?, fixed: Boolean, rows: List<SendRow>, scope: AssetId? = null): Outcome {
        if (c !is AddressClass.Valid || fixed) return Outcome(asset, null, false)
        if (asset != null && fits(c.kind, asset)) return Outcome(asset, null, true)
        if (asset != null && scope == null) return Outcome(null, cantGo(asset, c.kind), false)
        val fit = rows.filter { fits(c.kind, it.asset) }
        val only = fit.singleOrNull()?.takeIf { it.sendable && c.kind != AddressKind.ETHEREUM }
        return Outcome(only?.asset, null, only != null)
    }

    data class Outcome(val asset: AssetId?, val line: String?, val focusAmount: Boolean)

    data class Message(val text: String, val error: Boolean)

    fun message(c: AddressClass, asset: AssetId?, fixed: Boolean, rows: List<SendRow>, line: String?, chainError: String?, scope: AssetId? = null): Message? = when (c) {
        AddressClass.Empty -> null
        AddressClass.NotAddress, is AddressClass.Typo ->
            if (asset != null) (chainError ?: wrongFor(c, asset))?.let { Message(it, true) } else Message(typoText(c) ?: NOT_ADDRESS, true)
        is AddressClass.Valid -> when {
            asset != null && !fits(c.kind, asset) -> Message(if (fixed) refused(c.kind, asset) else cantGo(asset, c.kind), true)
            asset != null -> null
            line != null -> Message(line, false)
            else -> {
                val fit = rows.filter { fits(c.kind, it.asset) }
                when {
                    fit.isEmpty() && scope != null -> Message(cantGo(scope, c.kind), true)
                    fit.isEmpty() || fit.any { it.sendable } -> null
                    scope != null -> Message(noneOn(scope, c.kind), false)
                    else -> Message(nothingToSend(fit.map { it.asset }), false)
                }
            }
        }
    }

    private fun typoText(c: AddressClass): String? = when ((c as? AddressClass.Typo)?.kind) {
        AddressKind.BNB, AddressKind.ETHEREUM -> RecipientText.ETH_TYPO
        AddressKind.TRON -> RecipientText.TRON_TYPO
        AddressKind.SOLANA, AddressKind.BITCOIN, null -> null
    }

    private fun wrongFor(c: AddressClass, asset: AssetId): String? = typoText(c)?.takeIf { (c as AddressClass.Typo).kind.chain == asset.chain }

    fun verdict(c: AddressClass, asset: AssetId?): String? =
        (c as? AddressClass.Valid)?.takeIf { asset == null || fits(it.kind, asset) }?.let { if (asset != null) AddressKind.of(asset.chain).network else if (it.kind == AddressKind.ETHEREUM) null else it.kind.network }
}

class SendPicker(
    val network: Network,
    val fixed: AssetId?,
    initialAsset: AssetId?,
    initialTo: String?,
    val walletId: Long?,
    val scope: AssetId? = null,
    val chain: ChainKind? = null,
) {
    var toText by mutableStateOf("")
        private set

    var addr by mutableStateOf<AddressClass>(AddressClass.Empty)
        private set

    var asset by mutableStateOf(fixed ?: initialAsset)
        private set

    var listKind by mutableStateOf<AddressKind?>(null)
        private set

    var line by mutableStateOf<String?>(null)
        private set

    var trimmed by mutableStateOf(false)
        private set

    var focusAmount by mutableIntStateOf(0)
        private set

    var linkAmount by mutableStateOf<String?>(null)

    var rows: List<SendRow> = emptyList()

    var book by mutableStateOf<app.flickwallet.data.store.BookEntry?>(null)
        private set

    var bookCleared by mutableStateOf<app.flickwallet.data.store.BookEntry?>(null)

    fun pickBook(entry: app.flickwallet.data.store.BookEntry) {
        if (network != entry.network || asset?.chain != entry.chain) return
        trimmed = false
        linkAmount = null
        apply(entry.address)
        book = entry.takeIf { toText == it.address && asset?.chain == it.chain && network == it.network }
    }

    var scanChain by mutableStateOf<ChainKind?>(null)
        private set

    init {
        if (!initialTo.isNullOrEmpty()) apply(initialTo, focus = false)
    }

    fun setTo(text: String) {
        trimmed = false
        if (text != toText) linkAmount = null
        apply(text)
    }

    fun paste(raw: String) {
        val t = raw.trim()
        linkAmount = SendPick.linkAmount(t)
        apply(SendPick.linkAddress(t))
        trimmed = t != raw
    }

    fun scanned(target: Scan.Target) {
        if (target.evmChain != null && (asset?.chain ?: chain)?.let { it != target.evmChain } == true) return
        scanned(target.address)
        scanChain = target.evmChain
    }

    fun scanned(address: String) {
        trimmed = false
        linkAmount = null
        apply(address)
    }

    internal var recipientChanged: ((String) -> Unit)? = null

    private fun apply(text: String, focus: Boolean = true) {
        if (text == toText) return
        scanChain = null
        toText = text
        recipientChanged?.invoke(text)
        if (book?.address != text) book = null
        if (text.isNotEmpty()) bookCleared = null
        line = null
        val c = SendPick.classify(text, network)
        addr = c
        when (c) {
            AddressClass.Empty -> listKind = null
            is AddressClass.Valid -> listKind = c.kind
            else -> Unit
        }
        val o = SendPick.afterAddress(c, asset, fixed != null, rows, scope)
        asset = o.asset
        line = o.line
        if (o.focusAmount && focus) focusAmount++
    }

    fun choose(a: AssetId): Boolean {
        if (fixed != null || (chain ?: scanChain)?.let { it != a.chain } == true) return false
        val row = rows.firstOrNull { it.asset == a } ?: return false
        if (!SendPick.selectable(row, (addr as? AddressClass.Valid)?.kind, rows)) return false
        book?.let { b ->
            if (!app.flickwallet.core.AddressBookCore.compatible(b.chain, b.network, a.chain, network)) {
                bookCleared = b
                book = null
                apply("", focus = false)
            }
        }
        asset = a
        line = null
        if (addr is AddressClass.Valid) focusAmount++
        return true
    }

    fun reopen() {
        if (fixed != null) return
        asset = null
        line = null
    }

    fun canChange(currentRows: List<SendRow>): Boolean {
        if (fixed != null) return false
        val kind = (addr as? AddressClass.Valid)?.kind
        return currentRows.any { it.asset != asset && SendPick.selectable(it, kind, currentRows) }
    }

    val address: String? get() = (addr as? AddressClass.Valid)?.takeIf { v -> asset?.let { SendPick.fits(v.kind, it) } ?: true }?.normalized
}
