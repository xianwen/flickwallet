package app.flickwallet.data.format

import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.price.PricePair
import app.flickwallet.data.price.UsdPrices
import app.flickwallet.data.price.pricePair
import app.flickwallet.data.price.stable
import app.flickwallet.data.store.AssetSort
import app.flickwallet.data.store.BalanceRow
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.PriceRow
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus

data class AssetLine(
    val asset: AssetId,
    val name: String,
    val amount: String,
    val inFlight: String,
    val usd: String,
    val spendable: BigInteger,
    val inFlightUnits: String = "",
    val unread: Boolean = false,
    val priced: Boolean = true,
    val readFailed: Boolean = false,
    val usdValue: BigDecimal? = null,
    val busy: Boolean = false,
    val sending: Boolean = false,
    val stored: Boolean = true,
    val priceAtMs: Long? = null,
    val networks: List<AssetLine> = emptyList(),
    val partial: Boolean = false,
    val unit: AssetId = asset,
) {
    init {
        require(networks.all { it.networks.isEmpty() }) { "A network line of ${asset.name} has network lines" }
    }

    private val read: Boolean get() = !unread && !partial && stored

    val underOne: Boolean get() = AssetSort.underOne(read = read, zero = spendable.signum() == 0, usd = usdValue, busy = busy)

    val amountKind: AssetSort.Amount get() = when {
        spendable.signum() > 0 -> AssetSort.Amount.POSITIVE
        read && !busy -> AssetSort.Amount.ZERO
        else -> AssetSort.Amount.UNKNOWN
    }

    val underOneSettled: Boolean get() = AssetSort.underOne(read = read, zero = spendable.signum() == 0, usd = usdValue, busy = false)

    val parts: List<AssetLine> get() = networks.ifEmpty { listOf(this) }

    val underOneUntilMs: Long get() = when {
        !underOne -> 0L
        spendable.signum() == 0 || priceAtMs == null -> Long.MAX_VALUE
        else -> priceAtMs + HomeFormat.PRICE_HIDE_MS
    }
}

data class HomeView(
    val total: String,
    val totalLabel: String,
    val rows: List<AssetLine>,
    val loading: Boolean,
    val allZero: Boolean,
) {
    val assets: List<AssetLine> get() = rows.flatMap { it.parts }
}

object HomeFormat {
    const val PRICE_HIDE_MS = 7L * 24 * 3600 * 1000
    const val OLD_PRICE_MS = 2L * 3600 * 1000

    fun name(a: AssetId) = when (a) {
        AssetId.BNB -> app.flickwallet.core.ChainKind.BNB_NAME
        AssetId.BINANCE_PEG_USDT, AssetId.BINANCE_PEG_USDC -> a.symbol
        AssetId.ETH -> "Ethereum"
        AssetId.BTC -> "Bitcoin"
        AssetId.SOL, AssetId.USDC_SOL, AssetId.USDT_SOL, AssetId.TRX, AssetId.USDT_ETH, AssetId.USDC_ETH, AssetId.USDT_TRON -> a.symbol
    }

    fun network(a: AssetId): String? = when (a) {
        AssetId.USDC_ETH, AssetId.USDT_ETH -> "Ethereum"
        AssetId.USDC_SOL, AssetId.USDT_SOL -> "Solana"
        AssetId.USDT_TRON -> "Tron"
        AssetId.BINANCE_PEG_USDT, AssetId.BINANCE_PEG_USDC -> app.flickwallet.core.ChainKind.BNB_NAME
        AssetId.BNB, AssetId.BTC, AssetId.ETH, AssetId.TRX, AssetId.SOL -> null
    }

    fun fullName(a: AssetId, words: FormatWords = FormatWords.EN): String =
        network(a)?.let { FormatWords.fill(words.onNetwork, name(a), it) } ?: name(a)

    fun coin(a: AssetId): String = if (a.shared && !a.pegged) "${a.symbol}@${a.chain.name}" else a.symbol

    fun token(a: AssetId): String = a.symbol

    fun inFlight(activity: List<TxRow>): Map<AssetId, Pair<BigInteger, BigInteger>> =
        activity.filter { it.direction == Direction.OUT && it.logIndex == -1L && it.status.inFlight }
            .groupBy { it.asset }
            .mapValues { (_, rows) ->
                val sending = rows.filter { it.status != TxStatus.UNSEEN }.sumOf { it.amount }
                val unseen = rows.filter { it.status == TxStatus.UNSEEN }.sumOf { it.amount }
                sending to unseen
            }

    fun build(
        assets: List<AssetId>,
        balances: Map<AssetId, BalanceRow>,
        prices: Map<PricePair, PriceRow?>,
        activity: List<TxRow>,
        showUsd: Boolean,
        nowMs: Long,
        receiving: Map<AssetId, BigInteger> = emptyMap(),
        unread: Set<AssetId> = emptySet(),
        readFailed: Set<AssetId> = emptySet(),
        usdSymbol: String = Money.USD,
        words: FormatWords = FormatWords.EN,
    ): HomeView {
        val flight = inFlight(activity)
        val answers = UsdPrices.of(prices, nowMs)
        val zero = BigInteger.ZERO to BigInteger.ZERO

        fun line(a: AssetId, members: List<AssetId>, networks: List<AssetLine> = emptyList()): AssetLine {
            val read = members.filter { it !in unread }
            val unit = members.maxBy { it.decimals }
            check(members.all { it.token == unit.token && it.pricePair == a.pricePair && Money.shownDecimals(it) == Money.shownDecimals(a) }) {
                "${a.name}'s line adds unlike assets"
            }
            fun units(m: AssetId, v: BigInteger) = m.scaleTo(v, unit)
            val spendable = read.sumOf { m ->
                val bal = balances[m]?.units ?: BigInteger.ZERO
                val (s, u) = flight[m] ?: zero
                units(m, if (m == AssetId.BTC) bal else (bal - s - u).max(BigInteger.ZERO))
            }
            val sending = members.sumOf { units(it, (flight[it] ?: zero).first) }
            val unseen = members.sumOf { units(it, (flight[it] ?: zero).second) }
            val incoming = members.sumOf { units(it, receiving[it] ?: BigInteger.ZERO) }
            val coinPrice = prices[a.pricePair]?.takeIf { !a.stable && answers.answer(a) != null }
            val oldPrice = if (showUsd && coinPrice != null && nowMs - coinPrice.updatedAtSec * 1000 > OLD_PRICE_MS) {
                FormatWords.fill(words.priceFrom, time(coinPrice.updatedAtSec * 1000, nowMs, words = words))
            } else {
                ""
            }
            fun pending(amount: (BigInteger) -> String) = buildString {
                if (sending.signum() > 0) append(FormatWords.fill(words.sending, amount(sending)))
                if (unseen.signum() > 0) append(FormatWords.fill(words.noAnswer, amount(unseen)))
                if (incoming.signum() > 0) append(FormatWords.fill(words.receiving, amount(incoming)))
                append(oldPrice)
            }
            val allUnread = read.isEmpty()
            val usdValue = if (allUnread) null else Money.usdValue(spendable, unit, answers)
            return AssetLine(
                a, name(a), Money.amount(spendable, unit) + Money.NBSP + a.ticker, pending { Money.amount(it, unit) }, if (showUsd && usdValue != null) Money.usd(usdValue, usdSymbol) else "", spendable,
                pending { Money.detail(it, unit) + Money.NBSP + a.symbol },
                unread = allUnread, priced = showUsd, readFailed = members.any { it in readFailed }, usdValue = usdValue.takeIf { showUsd },
                busy = sending.signum() > 0 || unseen.signum() > 0 || incoming.signum() > 0, sending = sending.signum() > 0 || unseen.signum() > 0,
                stored = read.all { it in balances }, priceAtMs = coinPrice?.let { it.updatedAtSec * 1000 },
                networks = networks,
                partial = !allUnread && read.size < members.size,
                unit = unit,
            )
        }
        val rows = assets.groupBy { it.token }.map { (token, members) ->
            line(token, members, if (token.shared) members.map { line(it, listOf(it)) } else emptyList())
        }
        val values = rows.map { it.usdValue }
        val loading = balances.isEmpty()
        val eth = rows.firstOrNull { it.asset == AssetId.ETH }
        return HomeView(
            total = if (showUsd) Money.usdTotal(values, usdSymbol) else (eth ?: rows.first()).amount,
            totalLabel = if (showUsd || eth == null) words.total else words.ether,
            rows = rows,
            loading = loading,
            allZero = !loading && rows.all { it.spendable.signum() == 0 } && flight.isEmpty(),
        )
    }

    fun usableAnswer(price: PriceRow?, nowMs: Long): BigInteger? =
        price?.takeIf { nowMs - it.updatedAtSec * 1000 <= PRICE_HIDE_MS && it.answer.signum() > 0 }?.answer

    fun priceFrom(price: PriceRow?, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), words: FormatWords = FormatWords.EN): String? =
        price?.takeIf { usableAnswer(it, nowMs) != null && nowMs - it.updatedAtSec * 1000 > OLD_PRICE_MS }
            ?.let { time(it.updatedAtSec * 1000, nowMs, zone, words) }

    private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val DAY = DateTimeFormatter.ofPattern("d MMM, HH:mm:ss")
    private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy")
    private val DATE_TIME = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm:ss")

    fun dateTime(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone).format(DATE_TIME)

    fun day(ms: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), words: FormatWords = FormatWords.EN): String {
        val d = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone).toLocalDate()
        val today = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone).toLocalDate()
        return when (d) {
            today -> words.today
            today.minusDays(1) -> words.yesterday
            else -> d.format(DATE)
        }
    }

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
    private val GROUP = DateTimeFormatter.ofPattern("d MMM")

    const val TODAY = "Today"
    const val YESTERDAY = "Yesterday"

    fun group(ms: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val d = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone).toLocalDate()
        val today = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone).toLocalDate()
        return when {
            d == today -> TODAY
            d == today.minusDays(1) -> YESTERDAY
            d.year == today.year -> d.format(GROUP)
            else -> d.format(DATE)
        }
    }

    fun recentTime(ms: Long, nowMs: Long, zone: ZoneId, locale: Locale, words: FormatWords = FormatWords.EN): String {
        val t = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone)
        val today = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone).toLocalDate()
        val d = t.toLocalDate()
        return when {
            d == today -> t.format(DateTimeFormatter.ofPattern("HH:mm", locale))
            d == today.minusDays(1) -> words.yesterday
            d.year == today.year -> d.format(DateTimeFormatter.ofPattern("d MMM", locale))
            else -> d.format(DateTimeFormatter.ofPattern("d MMM yyyy", locale))
        }
    }

    fun clock(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone).format(CLOCK)

    fun time(ms: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), words: FormatWords = FormatWords.EN): String {
        val t = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone)
        val today = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone).toLocalDate()
        return when (t.toLocalDate()) {
            today -> t.format(TIME)
            today.minusDays(1) -> FormatWords.fill(words.yesterdayAt, t.format(TIME))
            else -> t.format(DAY)
        }
    }

    fun timeAlone(ms: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), words: FormatWords = FormatWords.EN): String = alone(time(ms, nowMs, zone, words))

    fun alone(text: String): String = text.replaceFirstChar { it.uppercase() }
}
