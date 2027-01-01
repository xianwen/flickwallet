package app.flickwallet.model

import app.flickwallet.R
import app.flickwallet.data.format.AssetLine
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.format.HomeView
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.AssetSort

object AssetPages {
    fun covers(page: AssetId, a: AssetId): Boolean = if (!network(page)) a.token == page.token else a.chain == page.chain

    fun network(page: AssetId): Boolean = !page.shared && !page.pegged

    fun lines(page: AssetId, view: HomeView): List<AssetLine> =
        if (!network(page) && !page.shared) view.assets.filter { it.asset == page }
        else if (page.shared) view.rows.firstOrNull { it.asset == page.token }?.parts.orEmpty()
        else view.assets.filter { it.asset.chain == page.chain }

    fun hidden(line: AssetLine): Boolean = line.amountKind == AssetSort.Amount.ZERO

    fun pageLine(line: AssetLine): AssetLine =
        line.copy(amount = Money.detail(line.spendable, line.asset) + Money.NBSP + line.asset.ticker, inFlight = line.inFlightUnits)

    data class Block(
        val lines: List<AssetLine>,
        val shown: List<AssetLine>,
        val zeros: Int,
        val label: Boolean,
        val card: Boolean,
        val hairline: Boolean,
        val notLoaded: List<String>,
        val dim: Boolean,
    )

    fun block(page: AssetId, lines: List<AssetLine>, open: Boolean): Block {
        val zeros = lines.count(::hidden)
        val card = lines.size > 1
        val shown = if (!card) emptyList() else if (open) lines else lines.filterNot(::hidden)
        val notLoaded = lines.filter { it.unread }.map { name(page, it.asset) }
        return Block(
            lines = lines,
            shown = shown,
            zeros = if (card) zeros else 0,
            label = card && shown.size != 1,
            card = card && shown.isNotEmpty(),
            hairline = card && shown.isEmpty(),
            notLoaded = notLoaded,
            dim = notLoaded.isNotEmpty() && lines.none { !it.unread && it.spendable.signum() > 0 },
        )
    }

    fun name(page: AssetId, a: AssetId): String =
        if (!network(page)) HomeFormat.network(a) ?: HomeFormat.name(a) else a.symbol

    fun usdTotal(page: AssetId, lines: List<AssetLine>, showUsd: Boolean, usdSymbol: String): String? {
        if (!network(page) || !showUsd || lines.size < 2) return null
        val held = lines.filter { it.spendable.signum() > 0 }
        if (held.isNotEmpty() && held.all { it.usdValue == null }) return null
        return Money.usdTotal(lines.map { it.usdValue }, usdSymbol)
    }

    fun notLoadedText(names: List<String>): String? =
        names.takeIf { it.isNotEmpty() }?.let { AppText(R.string.asset_page_not_loaded, it.joinToString(", ")) }

    fun send(page: AssetId, lines: List<AssetLine>): SendStart =
        if (!network(page)) {
            val fixed = (lines.filter { it.spendable.signum() > 0 }.singleOrNull() ?: lines.singleOrNull())?.asset
            SendStart(asset = fixed, fixed = fixed != null, token = page.token.takeIf { fixed == null })
        } else {
            val funded = lines.filter { it.spendable.signum() > 0 }
            val native = funded.firstOrNull { it.asset == page }
            val chosen = native ?: funded.singleOrNull()
            if (lines.size <= 1) SendStart(asset = page, fixed = true) else SendStart(asset = chosen?.asset, chain = page.chain)
        }

    fun sendReason(home: SendReason?): SendReason? = home?.takeIf { it != SendReason.NO_BALANCE }

    data class SendStart(val asset: AssetId?, val fixed: Boolean = false, val token: AssetId? = null, val chain: app.flickwallet.core.ChainKind? = null)
}
