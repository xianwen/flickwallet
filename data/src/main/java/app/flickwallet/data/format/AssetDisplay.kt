package app.flickwallet.data.format

import app.flickwallet.data.model.AssetId
import app.flickwallet.data.price.stable

data class AssetDisplay(val show: Show, val dollarMain: Boolean = true) {
    enum class Show { DOLLAR, TOKEN, BOTH }

    data class Value(val main: String, val sub: String?, val mainMuted: Boolean = false, val subMuted: Boolean = false, val unread: Boolean = false, val readFailed: Boolean = false)

    fun value(line: AssetLine): Value {
        if (line.unread) return Value(PENDING, null, mainMuted = true, unread = true, readFailed = line.readFailed)
        val usd = line.usd.takeIf { it.isNotEmpty() }
        return when {
            show == Show.TOKEN || !line.priced -> Value(line.amount, null)
            usd == null && show == Show.DOLLAR -> Value(PENDING, line.amount, mainMuted = true)
            usd == null -> if (dollarMain) Value(PENDING, line.amount, mainMuted = true) else Value(line.amount, PENDING, subMuted = true)
            show == Show.DOLLAR -> Value(usd, null)
            dollarMain -> Value(usd, line.amount)
            else -> Value(line.amount, usd)
        }
    }

    fun detail(line: AssetLine, usdSymbol: String = Money.USD): Value {
        val usd = if (line.usd.isEmpty()) line.usd else when (line.asset) {
            AssetId.SOL, AssetId.BNB, AssetId.ETH, AssetId.TRX -> line.usd
            AssetId.BTC, AssetId.USDT_ETH, AssetId.USDC_ETH, AssetId.USDT_TRON, AssetId.USDT_SOL, AssetId.BINANCE_PEG_USDC, AssetId.BINANCE_PEG_USDT, AssetId.USDC_SOL -> line.usdValue?.let { Money.usdDetail(it, stable(line.asset), usdSymbol) } ?: line.usd
        }
        return value(line.copy(amount = Money.detail(line.spendable, line.asset) + Money.NBSP + line.asset.ticker, usd = usd))
    }

    fun next(): AssetDisplay = CYCLE[(CYCLE.indexOf(this) + 1) % CYCLE.size]

    val needsPrice: Boolean get() = show != Show.TOKEN

    fun encode(): String = when (show) {
        Show.BOTH -> if (dollarMain) "BOTH_DOLLAR" else "BOTH_TOKEN"
        else -> show.name
    }

    companion object {
        const val PENDING = "\u2014"
        fun of(both: Boolean, dollarFirst: Boolean) = when {
            both -> AssetDisplay(Show.BOTH, dollarFirst)
            dollarFirst -> AssetDisplay(Show.DOLLAR, true)
            else -> AssetDisplay(Show.TOKEN, false)
        }

        fun stable(asset: AssetId): Boolean = asset.stable

        val CYCLE: List<AssetDisplay> =
            listOf(AssetDisplay(Show.BOTH, false), AssetDisplay(Show.BOTH, true), AssetDisplay(Show.DOLLAR, true), AssetDisplay(Show.TOKEN, false))

        @Suppress("UNUSED_PARAMETER")
        fun default(asset: AssetId) = AssetDisplay(Show.BOTH, false)

        fun decode(asset: AssetId, s: String?): AssetDisplay = when (s) {
            "DOLLAR" -> AssetDisplay(Show.DOLLAR, true)
            "TOKEN" -> AssetDisplay(Show.TOKEN, false)
            "BOTH_DOLLAR" -> AssetDisplay(Show.BOTH, true)
            "BOTH_TOKEN" -> AssetDisplay(Show.BOTH, false)
            else -> default(asset)
        }

        fun key(asset: AssetId) = "display_${asset.name}"

        fun legacyKey(asset: AssetId): String? = when (asset) {
            AssetId.USDT_ETH -> "display_USDT"
            AssetId.USDC_ETH -> "display_USDC"
            else -> null
        }
    }
}

fun Map<AssetId, AssetDisplay>.forAsset(asset: AssetId): AssetDisplay = this[asset.token] ?: AssetDisplay.default(asset)
