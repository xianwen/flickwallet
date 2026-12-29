package app.flickwallet.model

import java.time.ZoneId
import app.flickwallet.R
import app.flickwallet.core.ChainKind
import app.flickwallet.data.health.ChainHealth
import app.flickwallet.data.health.HostState
import app.flickwallet.data.health.HostState.State

import app.flickwallet.data.live.StatusTimes
object ServerList {
    enum class RowPill(@androidx.annotation.StringRes private val words: Int) {
        DOWN(R.string.server_pill_down), BLOCKED(R.string.server_pill_blocked), SLOW(R.string.server_pill_slow),
        RATE_LIMITED(R.string.server_pill_rate_limited), STOPPED(R.string.server_pill_stopped);

        val word: String get() = AppText(words)
    }

    data class Own(val health: HostState, val on: Boolean, val plain: Boolean = false)

    data class Row(
        val host: String,
        val pill: RowPill? = null,
        val second: String? = null,
        val own: ChainKind? = null,
        val dimmed: Boolean = false,
        val warn: Boolean = false,
    )

    data class Group(val label: String, val sentence: String?, val rows: List<Row>)

    data class View(val top: String?, val groups: List<Group>, val privacy: String)

    data class ChainGroup(
        val chain: ChainKind,
        val servers: List<HostState>,
        val history: List<HostState> = emptyList(),
        val own: Own? = null,
        val ownEntry: Boolean = false,
        val ownExclusive: Boolean = false,
        val account: Boolean = true,
    )

    data class Input(
        val nowMs: Long,
        val online: Boolean = true,
        val chains: List<ChainGroup>,
        val prices: List<HostState>,
        val pricesSavedMs: Long? = null,
    )

    fun label(chain: ChainKind): String = when (chain) {
        ChainKind.BTC -> "Bitcoin"
        ChainKind.ETH -> "Ethereum"
        ChainKind.SOLANA -> "Solana"
        ChainKind.TRON -> "Tron"
    }

    fun rank(chain: ChainKind): Int = when (chain) {
        ChainKind.BTC -> 0
        ChainKind.ETH -> 1
        ChainKind.TRON -> 2
        ChainKind.SOLANA -> 3
    }

    val TRON_ORDER = listOf("tron-rpc.publicnode.com", "api.trongrid.io")

    val CHECKING: String get() = AppText(R.string.server_checking)
    val USE_OWN: String get() = AppText(R.string.server_use_own)
    val YOUR_SERVER: String get() = AppText(R.string.server_yours)

    val YOUR_SERVER_PLAIN: String get() = AppText(R.string.server_row_not_encrypted)
    val NO_TRON: String get() = AppText(R.string.server_no_account)

    val PAUSED_LINE: String get() = AppText(R.string.server_sending_paused)
    val OFFLINE: String get() = AppText(R.string.server_offline)

    const val MAX_HOST = 34

    fun view(i: Input, at: (Long) -> String = { when_(it, i.nowMs) }): View {
        val chains = i.chains.sortedBy { rank(it.chain) }
        val all = chains.flatMap { c -> c.servers + listOfNotNull(c.own?.health) + c.history } + i.prices
        val top = when {
            !i.online -> OFFLINE
            all.none { it.state != State.UNKNOWN } -> CHECKING
            else -> null
        }
        val quiet = top != null
        val groups = chains.map { chain(it, quiet) } + prices(i, at, quiet)
        return View(top, groups, privacy(i))
    }

    fun health(c: ChainGroup): ChainHealth<ChainKind> {
        val own = c.own?.takeIf { it.on }
        val reads = if (own != null) listOf(own.health) + (if (c.ownExclusive) emptyList() else c.servers) else c.servers
        return ChainHealth(c.chain, reads + c.history.map { it.copy(roles = HostState.HISTORY) })
    }

    fun paused(c: ChainGroup): Boolean = health(c).offline

    private fun chain(c: ChainGroup, quiet: Boolean): Group {
        val label = label(c.chain)
        if (!c.account) return Group(label, NO_TRON, c.servers.map { Row(it.host, dimmed = true) })
        val history = c.history.map { h -> row(h.copy(state = if (h.state == State.SLOW) State.UP else h.state), quiet) }
        val own = c.own
        if (own != null && own.on) {
            val h = own.health
            val publics = if (c.ownExclusive) emptyList() else c.servers
            val sentence = if (!quiet && paused(c)) PAUSED_LINE else null
            val ownRow = if (h.host.isBlank()) Row(YOUR_SERVER, if (quiet) null else pill(h), h.reason?.words, c.chain)
            else row(h, quiet).copy(second = ownLine(own, quiet), own = c.chain, warn = ownWarns(own, quiet))
            return Group(label, sentence, listOf(ownRow) + publics.map { row(it, quiet) } + history)
        }
        val sentence = if (!quiet && paused(c)) PAUSED_LINE else null
        val entry = listOfNotNull(entry(own, c.chain).takeIf { c.ownEntry || own != null })
        return Group(label, sentence, c.servers.map { row(it, quiet) } + history + entry)
    }

    private fun prices(i: Input, at: (Long) -> String, quiet: Boolean): Group {
        val sentence = when {
            quiet -> null
            i.prices.isNotEmpty() && i.prices.all { down(it) } -> i.pricesSavedMs?.let { AppText(R.string.server_prices_from, at(it)) } ?: AppText(R.string.server_no_prices)
            else -> null
        }
        return Group(AppText(R.string.server_prices), sentence, i.prices.map { row(it, quiet) })
    }

    private fun down(h: HostState) = h.down

    private fun pill(h: HostState): RowPill? = when (h.state) {
        State.DOWN -> if (h.reason == HostState.Reason.BLOCKED) RowPill.BLOCKED else RowPill.DOWN
        State.STOPPED -> RowPill.STOPPED
        State.SLOW -> RowPill.SLOW
        State.RATE_LIMITED -> RowPill.RATE_LIMITED
        State.UP, State.UNKNOWN -> null
    }


    private fun row(h: HostState, quiet: Boolean) = Row(shortHost(h.host), if (quiet) null else pill(h), null)

    private fun ownLine(o: Own, quiet: Boolean): String = when {
        !quiet && o.health.state == State.STOPPED -> HostState.Reason.CERT_CHANGED.words
        o.plain -> YOUR_SERVER_PLAIN
        else -> YOUR_SERVER
    }

    private fun ownWarns(o: Own, quiet: Boolean): Boolean = !(!quiet && o.health.state == State.STOPPED) && o.plain

    private fun entry(own: Own?, chain: ChainKind) = Row(USE_OWN, second = own?.takeIf { !it.on }?.let { AppText(R.string.server_host_off, shortHost(it.health.host)) }, own = chain)

    fun shortHost(host: String): String {
        if (host.length <= MAX_HOST) return host
        val labels = host.split('.')
        if (labels.size < 3) return host.take(MAX_HOST - 1) + "…"
        val tail = labels.takeLast(2).joinToString(".")
        val keep = (MAX_HOST - tail.length - 1).coerceAtLeast(4)
        return host.take(keep).trimEnd('.') + "…" + tail
    }

    fun privacy(i: Input): String {
        val chains = i.chains.sortedBy { rank(it.chain) }
            .filter { it.account && !(it.own?.on == true && it.ownExclusive) }
            .map { label(it.chain) }
        val list = when (chains.size) {
            1 -> chains[0]
            else -> AppText(R.string.list_and, chains.dropLast(1).joinToString(", "), chains.last())
        }
        return AppText(R.string.server_privacy, list)
    }

    fun when_(ms: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        StatusTimes.clock(ms, nowMs, zone, AppFormatWords.current)
}
