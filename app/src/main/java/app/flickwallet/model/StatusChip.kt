package app.flickwallet.model

import app.flickwallet.R
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import app.flickwallet.core.ChainKind
import app.flickwallet.core.NetworkOrder

data class StatusChip(
    val mark: Mark?,
    val words: String,
    val arc: Boolean = false,
    val said: String? = null,
    val chains: List<ChainKind> = emptyList(),
) {
    enum class Mark { OFFLINE, NETWORKS }

    val isCount: Boolean get() = mark == Mark.NETWORKS && chains.size > StatusChips.MAX_NAMES

    val spoken: String get() {
        said?.let { return it }
        val base = when (mark) {
            null -> return StatusChips.REFRESHING
            Mark.OFFLINE -> AppText(R.string.chip_offline_spoken)
            Mark.NETWORKS -> if (isCount || chains.isEmpty()) AppText(R.string.chip_count_spoken, words)
                else AppText(R.string.chip_networks_spoken, words, StatusChips.joined(chains))
        }
        return if (arc) AppText(R.string.chip_trying_again, base) else base
    }

    fun withArc(on: Boolean): StatusChip? = if (mark == null && !on) null else copy(arc = on)
}

enum class ChipPlace {
    WALLET,

    SEND,

    SEND_PICKER,
}

object StatusChips {
    val OFFLINE: String get() = AppText(R.string.chip_offline)
    val REFRESHING: String get() = AppText(R.string.chip_refreshing)

    fun backgroundRead(): StatusChip = StatusChip(null, REFRESHING, arc = true)
    val CHECKED: String get() = AppText(R.string.chip_checked)
    val SERVERS: String get() = AppText(R.string.servers_title)
    val REFRESH: String get() = AppText(R.string.chip_refresh)
    val REFRESHED: String get() = AppText(R.string.chip_refreshed)

    const val ARC_MIN_MS = 600L

    val ORDER = NetworkOrder.DISPLAY

    const val MAX_NAMES = 2

    fun name(c: ChainKind): String = when (c) {
        ChainKind.BTC -> "Bitcoin"
        ChainKind.BNB -> ChainKind.BNB_NAME
        ChainKind.ETH -> "Ethereum"
        ChainKind.SOLANA -> "Solana"
        ChainKind.TRON -> "Tron"
    }

    fun joined(chains: List<ChainKind>): String {
        val n = ORDER.filter { it in chains }.map { name(it) }
        return if (n.size <= 1) n.firstOrNull().orEmpty() else AppText(R.string.list_and, n.dropLast(1).joinToString(", "), n.last())
    }

    fun networks(failed: List<ChainKind>): StatusChip {
        val named = ORDER.filter { it in failed }
        return StatusChip(StatusChip.Mark.NETWORKS, names(named), chains = named)
    }

    fun inScope(verdict: WalletVerdict, scope: Collection<ChainKind>?): List<ChainKind> =
        ORDER.filter { c -> verdict.of(c) != null && (scope == null || c in scope) }

    fun chip(
        verdict: WalletVerdict?,
        scope: Collection<ChainKind>?,
        place: ChipPlace = ChipPlace.WALLET,
        sendChain: ChainKind? = null,
    ): StatusChip? {
        if (verdict == null) return null
        val offline = verdict.offline
        return when (place) {
            ChipPlace.SEND_PICKER -> if (offline) sendOffline() else null
            ChipPlace.SEND -> {
                val c = sendChain ?: return null
                when {
                    !verdict.online -> sendOffline()
                    verdict.of(c)?.canSend == false -> unreachable(offline, c)
                    else -> null
                }
            }
            ChipPlace.WALLET -> {
                val chains = inScope(verdict, scope)
                val failed = chains.filter { verdict.of(it)!!.net == Net.FAILED }
                val base = when {
                    offline -> StatusChip(StatusChip.Mark.OFFLINE, OFFLINE)
                    failed.isNotEmpty() -> networks(failed)
                    else -> null
                }
                val refreshing = chains.any { verdict.of(it)!!.refreshing }
                when {
                    !refreshing -> base
                    base == null -> StatusChip(null, REFRESHING, arc = true)
                    else -> base.copy(arc = true)
                }
            }
        }
    }

    private fun unreachable(offline: Boolean, c: ChainKind) =
        if (offline) sendOffline()
        else StatusChip(StatusChip.Mark.NETWORKS, AppText(R.string.chip_network_offline, name(c)), said = AppText(R.string.chip_network_offline_spoken, name(c)), chains = listOf(c))

    private fun sendOffline() = StatusChip(StatusChip.Mark.OFFLINE, AppText(R.string.chip_offline), said = AppText(R.string.chip_offline_spoken))

    fun names(chains: List<ChainKind>): String {
        val named = ORDER.filter { it in chains }
        return if (named.size > MAX_NAMES) AppText(R.string.chip_networks_count, named.size)
        else AppText(R.string.chip_network_offline, named.joinToString(", ") { name(it) })
    }

    fun sendAnnouncement(chip: StatusChip?, chain: ChainKind): String =
        chip?.words ?: AppText(R.string.chip_network_available, name(chain))
}

class ChipHold {
    private var held: StatusChip? = null
    private var arcSince: Long? = null

    fun next(chip: StatusChip?, nowMs: Long): StatusChip? {
        val arcing = chip?.arc == true
        val since = arcSince
        return when {
            arcing && since == null -> {
                arcSince = nowMs
                held = chip
                chip
            }
            arcing -> held!!.withArc(true)
            since != null && nowMs - since < StatusChips.ARC_MIN_MS -> held!!.withArc(true)
            else -> {
                arcSince = null
                held = null
                chip
            }
        }
    }

    fun releaseAtMs(): Long? = arcSince?.plus(StatusChips.ARC_MIN_MS)
}

data class StatusSheet(
    val chip: StatusChip?,
    val rows: List<Row>,
    val servers: Boolean,
    val refreshing: Boolean,
) {
    data class Row(val chain: ChainKind, val name: String, val time: String, val dot: StatusChip.Mark?)

    val title: String get() = chip?.words ?: StatusChips.CHECKED

    companion object {
        fun of(verdict: WalletVerdict, scope: Collection<ChainKind>?, chip: StatusChip?, nowMs: Long, fromSend: Boolean = false, zone: ZoneId = ZoneId.systemDefault()): StatusSheet {
            val rows = StatusChips.inScope(verdict, scope).map { c ->
                val s = verdict.of(c)!!
                val dot = when {
                    !verdict.online -> null
                    s.net != Net.FAILED -> null
                    chip?.mark == StatusChip.Mark.OFFLINE -> StatusChip.Mark.OFFLINE
                    else -> StatusChip.Mark.NETWORKS
                }
                Row(c, StatusChips.name(c), s.lastGoodMs?.let { SheetTime.text(it, nowMs, zone) } ?: "—", dot)
            }
            return StatusSheet(
                chip = chip,
                rows = rows,
                servers = verdict.online && !fromSend,
                refreshing = StatusChips.inScope(verdict, scope).any { verdict.of(it)!!.refreshing },
            )
        }
    }
}

object SheetTime {
    private val MINUTES = DateTimeFormatter.ofPattern("HH:mm")
    private val DAY get() = DateTimeFormatter.ofPattern("d MMM", java.util.Locale.getDefault())

    fun text(ms: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone)
        val today = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone).toLocalDate()
        return if (t.toLocalDate() == today) t.format(MINUTES) else t.format(DAY)
    }
}
