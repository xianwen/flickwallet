package app.flickwallet.data.store

import java.math.BigDecimal
import app.flickwallet.data.model.AssetId

import app.flickwallet.data.format.Money
import app.flickwallet.data.price.UsdPrices
object AssetSort {
    enum class Mode { DEFAULT, BALANCE, CUSTOM }

    val FIXED: List<AssetId> = AssetId.entries

    data class Pref(
        val mode: Mode,
        val custom: List<AssetId>,
        val hidden: Set<AssetId> = emptySet(),
        val shown: Set<AssetId> = emptySet(),
        val hideSmall: Boolean = false,
        val showZero: Boolean = false,
    ) {
        val order: List<AssetId> get() = (custom + FIXED).distinct()

        fun pick(m: Mode): Pref = copy(mode = m)

        fun toggleHidden(asset: AssetId): Pref = copy(hidden = if (asset in hidden) hidden - asset else hidden + asset)

        fun choice(asset: AssetId): Choice = when (asset) {
            in hidden -> Choice.HIDDEN
            in shown -> Choice.SHOWN
            else -> Choice.AUTO
        }

        fun choose(asset: AssetId, c: Choice): Pref = when (c) {
            Choice.AUTO -> copy(hidden = hidden - asset, shown = shown - asset)
            Choice.SHOWN -> copy(hidden = hidden - asset, shown = shown + asset)
            Choice.HIDDEN -> copy(hidden = hidden + asset, shown = shown - asset)
        }

        fun dropped(before: List<AssetId>, after: List<AssetId>, pinned: Set<AssetId> = emptySet()): Pref {
            if (before == after) return this
            val moved = (after + order).distinct().filter { it !in pinned }.iterator()
            return copy(mode = Mode.CUSTOM, custom = order.map { if (it in pinned) it else moved.next() })
        }

        fun withFirstRunDefaults(): Pref = copy(shown = if (AssetId.BTC in hidden) emptySet() else setOf(AssetId.BTC), hideSmall = true)

        companion object {
            val DEFAULT = Pref(Mode.DEFAULT, emptyList())

            val FIRST_RUN = DEFAULT.withFirstRunDefaults()

            fun parse(mode: String, custom: String?, hidden: String? = null, shown: String? = null, hideSmall: Boolean = false, showZero: Boolean = false): Pref = Pref(
                when (mode) {
                    "VALUE" -> Mode.BALANCE
                    "NAME" -> Mode.DEFAULT
                    else -> Mode.entries.firstOrNull { it.name == mode } ?: Mode.DEFAULT
                },
                tokens(ids(custom)),
                tokens(ids(hidden), every = true).toSet(),
                tokens(ids(shown)).toSet(),
                hideSmall,
                showZero,
            )

            private fun ids(s: String?) = s.orEmpty().split(',').mapNotNull { id -> AssetId.stored(id) }.distinct()

            private fun tokens(ids: List<AssetId>, every: Boolean = false) =
                ids.map { it.token }.distinct().filter { t -> !every || t.members.all { it in ids } }
        }
    }

    data class Item(val asset: AssetId, val name: String, val usd: BigDecimal?, val balance: BigDecimal) {
        companion object {
            fun of(asset: AssetId, name: String, balance: BigDecimal, prices: UsdPrices): Item =
                Item(asset, name, Money.usdValue(balance, asset, prices), balance)
        }
    }

    fun <T> sort(items: List<T>, pref: Pref, key: (T) -> Item): List<T> {
        val fixed = compareBy<T> { FIXED.indexOf(key(it).asset).let { i -> if (i < 0) Int.MAX_VALUE else i } }
        val cmp: Comparator<T> = when (pref.mode) {
            Mode.BALANCE -> compareBy<T> { tier(key(it)) }.thenByDescending { key(it).takeIf { i -> tier(i) == 0 }?.usd }.then(fixed)
            Mode.DEFAULT -> fixed
            Mode.CUSTOM -> compareBy<T> { pref.custom.indexOf(key(it).asset).let { i -> if (i < 0) Int.MAX_VALUE else i } }.then(fixed)
        }
        return items.sortedWith(cmp)
    }

    private fun tier(i: Item): Int = when {
        i.balance.signum() == 0 -> 2
        i.usd == null -> 1
        else -> 0
    }

    fun move(order: List<AssetId>, asset: AssetId, by: Int, pinned: Set<AssetId> = emptySet()): List<AssetId> {
        val i = order.indexOf(asset)
        if (i < 0 || asset in pinned) return order
        var j = i + by
        while (j in order.indices && order[j] in pinned) j += by
        if (j !in order.indices) return order
        return order.toMutableList().also { it[i] = it[j]; it[j] = asset }
    }

    enum class Choice { AUTO, SHOWN, HIDDEN }

    enum class Seen(val onHome: Boolean) {
        SHOWN(true),
        PINNED(true),
        UNDER_ONE(false),
        HIDDEN(false),
    }

    private val ONE = BigDecimal.ONE

    fun underOne(read: Boolean, zero: Boolean, usd: BigDecimal?, busy: Boolean = false): Boolean = when {
        !read || busy -> false
        zero -> true
        else -> usd != null && usd < ONE
    }

    fun visibility(pref: Pref, under: Map<AssetId, Boolean>): Map<AssetId, Seen> {
        fun seen(a: AssetId, small: Boolean, rule: Boolean) = when {
            a in pref.hidden -> Seen.HIDDEN
            a in pref.shown -> if (pref.hideSmall) Seen.PINNED else Seen.SHOWN
            rule && small -> Seen.UNDER_ONE
            else -> Seen.SHOWN
        }
        val ruled = under.mapValues { (a, small) -> seen(a, small, pref.hideSmall) }
        if (!pref.hideSmall || ruled.values.any { it.onHome } || ruled.values.none { it == Seen.UNDER_ONE }) return ruled
        return under.mapValues { (a, small) -> seen(a, small, false) }
    }

    fun <T> onHome(pref: Pref, items: List<T>, asset: (T) -> AssetId?, under: (T) -> Boolean): List<T> {
        val seen = visibility(pref, items.mapNotNull { t -> asset(t)?.let { it to under(t) } }.toMap())
        return items.filter { t -> asset(t)?.let { seen[it]?.onHome } != false }
    }

    enum class Amount {
        ZERO,
        POSITIVE,
        UNKNOWN,
    }

    data class Zeros<T>(val rows: List<T>, val toggle: Boolean)

    fun <T> zeros(pref: Pref, items: List<T>, asset: (T) -> AssetId?, amount: (T) -> Amount): Zeros<T> {
        val hideable = { t: T -> amount(t) == Amount.ZERO && asset(t)?.let { it in pref.shown } != true }
        val toggle = items.any(hideable) && items.any { amount(it) == Amount.POSITIVE }
        return Zeros(if (toggle && !pref.showZero) items.filterNot(hideable) else items, toggle)
    }

    fun <T> home(pref: Pref, items: List<T>, asset: (T) -> AssetId?, under: (T) -> Boolean, amount: (T) -> Amount): Zeros<T> {
        if (!pref.hideSmall) return zeros(pref, onHome(pref, items, asset, under), asset, amount)
        val seen = visibility(pref, items.mapNotNull { t -> asset(t)?.let { it to under(t) } }.toMap())
        val kept = items.filter { t -> asset(t)?.let { seen[it] != Seen.HIDDEN } != false }
        val auto = { t: T -> asset(t)?.let { seen[it] == Seen.UNDER_ONE } == true }
        val toggle = kept.any(auto)
        return Zeros(if (toggle && !pref.showZero) kept.filterNot(auto) else kept, toggle)
    }
}
