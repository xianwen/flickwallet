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

enum class AddressKind(val chain: ChainKind, val network: String, private val article: String) {
    BITCOIN(ChainKind.BTC, "Bitcoin", "a"),
    ETHEREUM(ChainKind.ETH, "Ethereum", "an"),
    SOLANA(ChainKind.SOLANA, "Solana", "a"),
    TRON(ChainKind.TRON, "Tron", "a"),
    ;

    val withArticle: String get() = "$article $network address"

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
    const val NOT_ADDRESS = "Not a Bitcoin, Ethereum, Tron or Solana address."
    const val ADDRESS = "Address"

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
        AddressKind.ETHEREUM -> FlickCore.validateAddress(network, t)
        AddressKind.SOLANA -> FlickCore.validateAddress(ChainKind.SOLANA, network, t)
        AddressKind.TRON -> FlickCore.validateAddress(ChainKind.TRON, network, t)
    }

    fun fits(kind: AddressKind, asset: AssetId): Boolean = asset.chain == kind.chain

    fun placeholder(asset: AssetId?): String = when (asset?.chain) {
        null -> ADDRESS
        ChainKind.ETH -> "Ethereum address"
        ChainKind.BTC -> "Bitcoin address"
        ChainKind.SOLANA -> "Solana address"
        ChainKind.TRON -> "Tron address"
    }

    fun cantGo(asset: AssetId, kind: AddressKind): String = "${asset.symbol} can't go to ${kind.withArticle}."

    fun refused(kind: AddressKind, asset: AssetId): String =
        if (asset.chain == ChainKind.SOLANA) cantGo(asset, kind) else "${asset.symbol} needs ${AddressKind.of(asset.chain).withArticle}."

    fun nothingToSend(assets: List<AssetId>): String {
        if (assets == listOf(AssetId.BTC)) return "No Bitcoin to send."
        val s = assets.map { it.symbol }.distinct()
        val words = if (s.size <= 1) s.joinToString() else s.dropLast(1).joinToString(", ") + " or " + s.last()
        return "No $words to send."
    }

    fun shown(rows: List<SendRow>, listKind: AddressKind?): List<SendRow> =
        if (listKind == null) rows else rows.filter { fits(listKind, it.asset) }

    fun selectable(row: SendRow, kind: AddressKind?): Boolean = row.sendable && (kind == null || fits(kind, row.asset))

    fun afterAddress(c: AddressClass, asset: AssetId?, fixed: Boolean, rows: List<SendRow>): Outcome {
        if (c !is AddressClass.Valid || fixed) return Outcome(asset, null, false)
        if (asset != null) {
            return if (fits(c.kind, asset)) Outcome(asset, null, true) else Outcome(null, cantGo(asset, c.kind), false)
        }
        val fit = rows.filter { fits(c.kind, it.asset) }
        val only = fit.singleOrNull()?.takeIf { it.sendable }
        return Outcome(only?.asset, null, only != null)
    }

    data class Outcome(val asset: AssetId?, val line: String?, val focusAmount: Boolean)

    data class Message(val text: String, val error: Boolean)

    fun message(c: AddressClass, asset: AssetId?, fixed: Boolean, rows: List<SendRow>, line: String?, chainError: String?): Message? = when (c) {
        AddressClass.Empty -> null
        AddressClass.NotAddress, is AddressClass.Typo ->
            if (asset != null) (chainError ?: wrongFor(c, asset))?.let { Message(it, true) } else Message(typoText(c) ?: NOT_ADDRESS, true)
        is AddressClass.Valid -> when {
            asset != null && !fits(c.kind, asset) -> Message(if (fixed) refused(c.kind, asset) else cantGo(asset, c.kind), true)
            asset != null -> null
            line != null -> Message(line, false)
            else -> {
                val fit = rows.filter { fits(c.kind, it.asset) }
                if (fit.isNotEmpty() && fit.none { it.sendable }) Message(nothingToSend(fit.map { it.asset }), false) else null
            }
        }
    }

    private fun typoText(c: AddressClass): String? = when ((c as? AddressClass.Typo)?.kind) {
        AddressKind.ETHEREUM -> RecipientText.ETH_TYPO
        AddressKind.TRON -> RecipientText.TRON_TYPO
        AddressKind.SOLANA, AddressKind.BITCOIN, null -> null
    }

    private fun wrongFor(c: AddressClass, asset: AssetId): String? = typoText(c)?.takeIf { (c as AddressClass.Typo).kind.chain == asset.chain }

    fun verdict(c: AddressClass, asset: AssetId?): String? =
        (c as? AddressClass.Valid)?.takeIf { asset == null || fits(it.kind, asset) }?.let { it.kind.network }
}

class SendPicker(
    private val network: Network,
    val fixed: AssetId?,
    initialAsset: AssetId?,
    initialTo: String?,
    val walletId: Long?,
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

    private fun apply(text: String, focus: Boolean = true) {
        if (text == toText) return
        toText = text
        line = null
        val c = SendPick.classify(text, network)
        addr = c
        when (c) {
            AddressClass.Empty -> listKind = null
            is AddressClass.Valid -> listKind = c.kind
            else -> Unit
        }
        val o = SendPick.afterAddress(c, asset, fixed != null, rows)
        asset = o.asset
        line = o.line
        if (o.focusAmount && focus) focusAmount++
    }

    fun choose(a: AssetId): Boolean {
        if (fixed != null) return false
        val row = rows.firstOrNull { it.asset == a } ?: return false
        if (!SendPick.selectable(row, (addr as? AddressClass.Valid)?.kind)) return false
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

    fun canChange(): Boolean {
        if (fixed != null) return false
        val kind = (addr as? AddressClass.Valid)?.kind
        return rows.count { SendPick.selectable(it, kind) && it.asset != asset } > 0
    }

    val address: String? get() = (addr as? AddressClass.Valid)?.takeIf { v -> asset?.let { SendPick.fits(v.kind, it) } ?: true }?.normalized
}
