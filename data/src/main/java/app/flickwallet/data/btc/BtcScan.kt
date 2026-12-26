package app.flickwallet.data.btc


data class BtcScanState(
    val version: Int = VERSION,
    val usedReceive: Set<Int> = emptySet(),
    val usedChange: Set<Int> = emptySet(),
    val nextChange: Int = 0,
    val fullScanAt: Long? = null,
    val probeFirst: Boolean = false,
) {
    val needsFullScan: Boolean get() = version < VERSION || fullScanAt == null

    companion object {
        const val VERSION = 2

        const val GAP_LIMIT = 20

        fun createdEmpty(nowMs: Long) = BtcScanState(fullScanAt = nowMs)

        fun probe() = BtcScanState(fullScanAt = null, probeFirst = true)
    }
}

data class BtcScanProgress(val chain: Int, val next: Int, val gap: Int, val usedReceive: Set<Int>, val usedChange: Set<Int>) {
    fun encode(): String = "1;$chain;$next;$gap;${usedReceive.sorted().joinToString(",")};${usedChange.sorted().joinToString(",")}"

    companion object {
        val START = BtcScanProgress(0, 0, 0, emptySet(), emptySet())

        fun decode(s: String?): BtcScanProgress? {
            val p = s?.split(";") ?: return null
            if (p.size != 6 || p[0] != "1") return null
            fun set(x: String) = x.split(",").filter { it.isNotEmpty() }.mapNotNull { it.toIntOrNull() }.toSet()
            return runCatching { BtcScanProgress(p[1].toInt(), p[2].toInt(), p[3].toInt(), set(p[4]), set(p[5])) }.getOrNull()
        }
    }
}

fun interface BtcAddresses {
    fun at(change: Int, index: Int): String
}

class BtcScanner(private val indexer: BtcIndexer, private val addresses: BtcAddresses) {

    private suspend fun walk(from: Int, used: MutableSet<Int>, change: Int = 1, gap0: Int = 0, step: (suspend (next: Int, gap: Int) -> Unit)? = null): Int {
        var gap = gap0
        var n = from
        while (gap < BtcScanState.GAP_LIMIT) {
            if (indexer.txCount(addresses.at(change, n)) > 0) {
                used += n
                gap = 0
            } else {
                gap++
            }
            n++
            step?.invoke(n, gap)
        }
        return (used.maxOrNull() ?: -1) + 1
    }

    suspend fun fullScan(nowMs: Long, from: BtcScanProgress = BtcScanProgress.START, save: (suspend (BtcScanProgress) -> Unit)? = null): BtcScanState {
        val receive = HashSet(from.usedReceive)
        var p = from
        if (p.chain == 0) {
            walk(p.next, receive, change = 0, gap0 = p.gap) { n, g -> save?.invoke(BtcScanProgress(0, n, g, receive.toSet(), emptySet())) }
            p = BtcScanProgress(1, 0, 0, receive.toSet(), emptySet())
            save?.invoke(p)
        }
        val used = HashSet(p.usedChange)
        walk(p.next, used, gap0 = p.gap) { n, g -> save?.invoke(BtcScanProgress(1, n, g, receive.toSet(), used.toSet())) }
        val next = (used.maxOrNull() ?: -1) + 1
        return BtcScanState(BtcScanState.VERSION, receive, used, next, nowMs)
    }

    suspend fun extend(state: BtcScanState): BtcScanState {
        if (indexer.txCount(addresses.at(1, state.nextChange)) == 0) return state
        val used = state.usedChange.toMutableSet()
        used += state.nextChange
        val next = walk(state.nextChange + 1, used)
        return state.copy(usedChange = used, nextChange = maxOf(next, state.nextChange + 1))
    }

    fun watched(state: BtcScanState): List<Pair<Int, Int>> =
        (listOf(0 to 0) + state.usedReceive.sorted().map { 0 to it }).distinct() + state.usedChange.sorted().map { 1 to it } + listOf(1 to state.nextChange)
}
