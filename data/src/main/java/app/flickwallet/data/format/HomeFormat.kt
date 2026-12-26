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
) {
    val underOne: Boolean get() = AssetSort.underOne(read = !unread && stored, zero = spendable.signum() == 0, usd = usdValue, busy = busy)

    val underOneSettled: Boolean get() = AssetSort.underOne(read = !unread && stored, zero = spendable.signum() == 0, usd = usdValue, busy = false)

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
)

object HomeFormat {
    const val PRICE_HIDE_MS = 7L * 24 * 3600 * 1000
    const val OLD_PRICE_MS = 2L * 3600 * 1000

    fun name(a: AssetId) = when (a) {
        AssetId.ETH -> "Ethereum"
        AssetId.BTC -> "Bitcoin"
        AssetId.SOL, AssetId.USDC_SOL, AssetId.USDT_SOL, AssetId.TRX, AssetId.USDT_ETH, AssetId.USDC_ETH, AssetId.USDT_TRON -> a.symbol
    }

    fun network(a: AssetId): String? = when (a) {
        AssetId.USDC_ETH, AssetId.USDT_ETH -> "Ethereum"
        AssetId.USDC_SOL, AssetId.USDT_SOL -> "Solana"
        AssetId.USDT_TRON -> "Tron"
        AssetId.BTC, AssetId.ETH, AssetId.TRX, AssetId.SOL -> null
    }

    fun fullName(a: AssetId): String = network(a)?.let { "${name(a)} on $it" } ?: name(a)

    fun coin(a: AssetId): String = when (a) {
        AssetId.USDT_TRON -> "USDT@TRON"
        AssetId.USDC_SOL, AssetId.USDT_SOL -> a.symbol + "@SOLANA"
        AssetId.BTC, AssetId.ETH, AssetId.SOL, AssetId.TRX, AssetId.USDT_ETH, AssetId.USDC_ETH -> a.symbol
    }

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
    ): HomeView {
        val flight = inFlight(activity)
        val answers = UsdPrices.of(prices, nowMs)
        val values = ArrayList<BigDecimal?>()
        val rows = assets.map { a ->
            val bal = balances[a]?.units ?: BigInteger.ZERO
            val (sending, unseen) = flight[a] ?: (BigInteger.ZERO to BigInteger.ZERO)
            val spendable = if (a == AssetId.BTC) bal else (bal - sending - unseen).max(BigInteger.ZERO)
            val coinPrice = prices[a.pricePair]?.takeIf { !a.stable && answers.answer(a) != null }
            val oldPrice = if (showUsd && coinPrice != null && nowMs - coinPrice.updatedAtSec * 1000 > OLD_PRICE_MS) {
                ", price from ${time(coinPrice.updatedAtSec * 1000, nowMs)}"
            } else {
                ""
            }
            fun pending(amount: (BigInteger) -> String) = buildString {
                if (sending.signum() > 0) append(", ${amount(sending)} sending")
                if (unseen.signum() > 0) append(", ${amount(unseen)} no answer yet")
                receiving[a]?.takeIf { it.signum() > 0 }?.let { append(", ${amount(it)} receiving") }
                append(oldPrice)
            }
            val inflight = pending { Money.amount(it, a) }
            val inflightUnits = pending { Money.detailWithUnit(it, a) }
            val usdValue = if (a in unread) null else Money.usdValue(spendable, a, answers)
            values += usdValue
            val busy = sending.signum() > 0 || unseen.signum() > 0 || (receiving[a]?.signum() ?: 0) > 0
            AssetLine(
                a, name(a), Money.amountWithUnit(spendable, a), inflight, if (showUsd && usdValue != null) Money.usd(usdValue) else "", spendable, inflightUnits,
                unread = a in unread, priced = showUsd, readFailed = a in readFailed, usdValue = usdValue.takeIf { showUsd }, busy = busy, sending = sending.signum() > 0 || unseen.signum() > 0, stored = a in balances,
                priceAtMs = coinPrice?.let { it.updatedAtSec * 1000 },
            )
        }
        val loading = balances.isEmpty()
        val eth = rows.first { it.asset == AssetId.ETH }
        return HomeView(
            total = if (showUsd) Money.usdTotal(values) else eth.amount,
            totalLabel = if (showUsd) "Total" else "Ether",
            rows = rows,
            loading = loading,
            allZero = !loading && rows.all { it.spendable.signum() == 0 } && flight.isEmpty(),
        )
    }

    fun usableAnswer(price: PriceRow?, nowMs: Long): BigInteger? =
        price?.takeIf { nowMs - it.updatedAtSec * 1000 <= PRICE_HIDE_MS && it.answer.signum() > 0 }?.answer

    fun priceFrom(price: PriceRow?, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String? =
        price?.takeIf { usableAnswer(it, nowMs) != null && nowMs - it.updatedAtSec * 1000 > OLD_PRICE_MS }
            ?.let { time(it.updatedAtSec * 1000, nowMs, zone) }

    private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val DAY = DateTimeFormatter.ofPattern("d MMM, HH:mm:ss")
    private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy")
    private val DATE_TIME = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm:ss")

    fun dateTime(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone).format(DATE_TIME)

    fun day(ms: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val d = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone).toLocalDate()
        val today = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone).toLocalDate()
        return when (d) {
            today -> "today"
            today.minusDays(1) -> "yesterday"
            else -> d.format(DATE)
        }
    }

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
    private val GROUP = DateTimeFormatter.ofPattern("d MMM")

    fun group(ms: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val d = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone).toLocalDate()
        val today = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone).toLocalDate()
        return when {
            d == today -> "Today"
            d == today.minusDays(1) -> "Yesterday"
            d.year == today.year -> d.format(GROUP)
            else -> d.format(DATE)
        }
    }

    fun recentTime(ms: Long, nowMs: Long, zone: ZoneId, locale: Locale): String {
        val t = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone)
        val today = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone).toLocalDate()
        val d = t.toLocalDate()
        return when {
            d == today -> t.format(DateTimeFormatter.ofPattern("HH:mm", locale))
            d == today.minusDays(1) -> "yesterday"
            d.year == today.year -> d.format(DateTimeFormatter.ofPattern("d MMM", locale))
            else -> d.format(DateTimeFormatter.ofPattern("d MMM yyyy", locale))
        }
    }

    fun clock(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone).format(CLOCK)

    fun time(ms: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone)
        val today = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone).toLocalDate()
        return when (t.toLocalDate()) {
            today -> t.format(TIME)
            today.minusDays(1) -> "yesterday " + t.format(TIME)
            else -> t.format(DAY)
        }
    }

    fun timeAlone(ms: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String = alone(time(ms, nowMs, zone))

    fun alone(text: String): String = text.replaceFirstChar { it.uppercase() }
}
