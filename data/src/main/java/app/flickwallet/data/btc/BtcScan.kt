package app.flickwallet.data.btc

data class BtcScanState(
    val version: Int = VERSION,
    val usedReceive: Set<Int> = emptySet(),
    val usedChange: Set<Int> = emptySet(),
    val nextChange: Int = 0,
    val fullScanAt: Long? = null,
    val probeFirst: Boolean = false,
    val receiveCursor: Int = 0,
    val shownReceive: Set<Int> = emptySet(),
) {
    val cursor: Int get() = receiveCursor

    val usedNext: Int get() = (usedReceive.maxOrNull() ?: -1) + 1

    fun advanced(reach: Int): BtcScanState = copy(receiveCursor = maxOf(receiveCursor, minOf(usedNext, reach + GAP_LIMIT)))

    fun keeping(old: BtcScanState?): BtcScanState =
        if (old == null) this else copy(usedReceive = usedReceive + old.usedReceive, receiveCursor = maxOf(receiveCursor, old.receiveCursor), shownReceive = shownReceive + old.shownReceive)

    val needsFullScan: Boolean get() = version < VERSION || fullScanAt == null

    companion object {
        const val VERSION = 2

        const val GAP_LIMIT = 20

        fun reach(listed: Collection<Int>): Int {
            var last = -1
            for (i in listed.distinct().sorted()) if (i <= last + GAP_LIMIT) last = i else break
            return last
        }

        fun createdEmpty(nowMs: Long) = BtcScanState(fullScanAt = nowMs)

        fun probe() = BtcScanState(fullScanAt = null, probeFirst = true)
    }
}

data class BtcScanProgress(
    val chain: Int,
    val next: Int,
    val gap: Int,
    val usedReceive: Set<Int>,
    val usedChange: Set<Int>,
    val found: Map<Pair<Int, Int>, BtcAddressBalance> = emptyMap(),
) {
    fun encode(): String = "1;$chain;$next;$gap;${usedReceive.sorted().joinToString(",")};${usedChange.sorted().joinToString(",")}" +
        if (found.isEmpty()) "" else ";" + found.entries.sortedWith(compareBy({ it.key.first }, { it.key.second }))
            .joinToString(",") { (at, b) -> "${at.first}.${at.second}.${b.confirmedSat}.${b.mempoolSat}" }

    companion object {
        val START = BtcScanProgress(0, 0, 0, emptySet(), emptySet())

        fun decode(s: String?): BtcScanProgress? {
            val p = s?.split(";") ?: return null
            if ((p.size != 6 && p.size != 7) || p[0] != "1") return null
            fun set(x: String) = x.split(",").filter { it.isNotEmpty() }.mapNotNull { it.toIntOrNull() }.toSet()
            fun found(x: String) = x.split(",").filter { it.isNotEmpty() }.mapNotNull { e ->
                val f = e.split(".")
                if (f.size != 4) null else runCatching { (f[0].toInt() to f[1].toInt()) to BtcAddressBalance(f[2].toLong(), f[3].toLong()) }.getOrNull()
            }.toMap()
            return runCatching { BtcScanProgress(p[1].toInt(), p[2].toInt(), p[3].toInt(), set(p[4]), set(p[5]), if (p.size == 7) found(p[6]) else emptyMap()) }.getOrNull()
        }
    }
}

fun interface BtcAddresses {
    fun at(change: Int, index: Int): String
}

class BtcScanner(private val indexer: BtcIndexer, private val addresses: BtcAddresses) {

    private suspend fun walk(
        from: Int,
        used: MutableSet<Int>,
        change: Int = 1,
        gap0: Int = 0,
        found: MutableMap<Pair<Int, Int>, BtcAddressBalance>? = null,
        step: (suspend (next: Int, gap: Int) -> Unit)? = null,
    ): Int {
        var gap = gap0
        var n = from
        while (gap < BtcScanState.GAP_LIMIT) {
            val s = indexer.scanStats(addresses.at(change, n))
            if (s.txCount > 0) {
                used += n
                gap = 0
                s.balance?.let { found?.put(change to n, it) }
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
        val found = HashMap(from.found)
        var p = from
        if (p.chain == 0) {
            walk(p.next, receive, change = 0, gap0 = p.gap, found = found) { n, g -> save?.invoke(BtcScanProgress(0, n, g, receive.toSet(), emptySet(), found.toMap())) }
            p = BtcScanProgress(1, 0, 0, receive.toSet(), emptySet(), found.toMap())
            save?.invoke(p)
        }
        val used = HashSet(p.usedChange)
        walk(p.next, used, gap0 = p.gap, found = found) { n, g -> save?.invoke(BtcScanProgress(1, n, g, receive.toSet(), used.toSet(), found.toMap())) }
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
        ((0..state.cursor).map { 0 to it } + state.usedReceive.sorted().map { 0 to it }).distinct() + state.usedChange.sorted().map { 1 to it } + listOf(1 to state.nextChange)

    fun open(state: BtcScanState): Set<Pair<Int, Int>> =
        (setOf(0 to 0, 1 to state.nextChange) + (maxOf(0, state.cursor - OPEN_BACK)..state.cursor).map { 0 to it })

    fun ahead(state: BtcScanState): List<Int> = ((state.cursor + 1) until (state.cursor + BtcScanState.GAP_LIMIT)).toList()

    companion object {
        const val OPEN_BACK = 4
    }
}
