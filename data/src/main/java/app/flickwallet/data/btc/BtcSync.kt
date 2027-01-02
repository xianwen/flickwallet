package app.flickwallet.data.btc

import app.flickwallet.data.store.BtcIssued
import java.util.concurrent.ConcurrentHashMap
import app.flickwallet.core.ChainKind
import app.flickwallet.core.CoreFailure
import app.flickwallet.core.FlickCore
import app.flickwallet.data.diag.Diag
import app.flickwallet.data.rpc.BroadcastResult
import app.flickwallet.data.send.CheckedTx
import app.flickwallet.data.send.OwnSends
import app.flickwallet.data.send.PendingProbe
import app.flickwallet.data.send.PendingTracker
import app.flickwallet.data.send.Rebroadcast
import app.flickwallet.data.send.TxMoves
import app.flickwallet.data.send.TxVerdict
import app.flickwallet.core.Network
import app.flickwallet.data.history.HistorySkips
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletRepository
import app.flickwallet.data.store.Wallets
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import app.flickwallet.data.net.HeadTracker
import app.flickwallet.data.net.HostCaps
import app.flickwallet.data.net.RateWindow
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.sync.Disposition
import app.flickwallet.data.sync.ReadOrder
import app.flickwallet.data.sync.commit

import app.flickwallet.core.Signed
data class BtcNetwork(
    val network: Network,
    val indexerUrl: String,
    val fallbackIndexerUrl: String? = null,
    val moreIndexerUrls: List<String> = emptyList(),
    val slots: Int = SLOTS,
    val serverCaps: HostCaps = SERVER_CAPS,
    val windows: Map<String, RateWindow> = WINDOWS,
) {
    fun gate(): BtcRequestGate = BtcRequestGate(slots, serverCaps, windows = windows)

    fun indexer(servers: BtcServers? = null, gate: BtcRequestGate? = null): BtcIndexer {
        val page: (suspend (String) -> Unit)? = gate?.let { g -> { host -> g.token(kotlin.coroutines.coroutineContext[BtcRequestOwner], host, "txs page") } }
        fun one(url: String): BtcIndexer = EsploraIndexer(url, nextPage = page).let { if (servers != null) MeasuredIndexer(it, servers) else it }.let { if (gate != null) GatedIndexer(it, gate) else it }
        val urls = listOf(indexerUrl) + listOfNotNull(fallbackIndexerUrl) + moreIndexerUrls
        return if (urls.size > 1) FailoverIndexer(urls.map { one(it) }, hasBudget = gate?.let { g -> g::hasBudget }) else one(indexerUrl)
    }

    companion object {
        const val SLOTS = 2

        val SERVER_CAPS = HostCaps(ratePerSecond = 1.0, burst = 10)

        val WINDOWS: Map<String, RateWindow> = mapOf("blockstream.info" to RateWindow(600, RateWindow.HOUR_MS))

        const val LAST_RESORT_URL = "https://mempool.bullbitcoin.com/api"

        val MAINNET = BtcNetwork(Network.MAINNET, "https://mempool.space/api", fallbackIndexerUrl = "https://blockstream.info/api", moreIndexerUrls = listOf(LAST_RESORT_URL))
        val TESTNET = BtcNetwork(Network.TESTNET, "https://mempool.space/testnet4/api")
        fun of(network: Network) = if (network == Network.MAINNET) MAINNET else TESTNET
    }
}

data class BtcReceiveAddress(val index: Int, val address: String, val txCount: Int?, val balanceSat: Long?, val used: Boolean, val unread: Boolean = false, val change: Boolean = false)

data class BtcSpendable(val coins: List<BtcCoin>, val changeIndex: Int, val feeRates: Map<Int, Double>)

class BtcSync(
    private val store: Store,
    private val wallets: Wallets,
    val net: BtcNetwork,
    private val indexer: BtcIndexer = net.indexer(),
    private val now: () -> Long = System::currentTimeMillis,
    private val requests: BtcRequestCounter? = null,
    private val log: ((String) -> Unit)? = null,
) {
    companion object {
        const val SCAN_PROGRESS = "btc_scan_progress"

        const val ADDRESS_COUNTS = "btc_address_counts"

        internal const val READ_PARALLEL = 4

        internal fun encodeCounts(m: Map<String, Pair<Int, Long>>): String =
            m.entries.sortedBy { it.key }.joinToString(";") { "${it.key}:${it.value.first}:${it.value.second}" }

        internal fun decodeCounts(s: String?): Map<String, Pair<Int, Long>> =
            s.orEmpty().split(';').mapNotNull { e ->
                val p = e.split(':')
                val n = p.getOrNull(1)?.toIntOrNull()
                val sat = p.getOrNull(2)?.toLongOrNull()
                if (p.size == 3 && p[0].isNotEmpty() && n != null && sat != null) p[0] to (n to sat) else null
            }.toMap()

        private const val HISTORY_CONFIRMED = 200

        const val SEND_WAIT_MS = 10_000L

        private const val BLOCK_MS = 600_000L

        private const val MAX_AHEAD_BLOCKS = 1_000L

        const val TIP_AHEAD = "tip ahead of the network"

        const val IN_FLIGHT_MS = 120_000L

        const val NEGATIVE_NEEDS = 2

        private const val ANOTHER_TXID = "the server answered another transaction id"

        const val ROTATE = 2

        private const val MAX_PASSES = 64

        const val UNREADABLE_HISTORY = "a transaction in this wallet's history cannot be read"

        const val SKIPS_FULL = "too many unreadable transactions in this wallet's history"
    }

    val heads = HeadTracker(MAX_AHEAD_BLOCKS, BLOCK_MS, object : Clock {
        override fun nowMs() = now()
        override fun monoMs() = now()
    }, health = { host -> indexer.health(host) })

    private fun checked(tip: Long): Long {
        val from = indexer.host
        if (heads.offer(from, tip)) return tip
        indexer.reject(from)
        throw BtcIndexerException("$TIP_AHEAD: $tip from $from", serverError = true)
    }

    fun onNetworkBack() = indexer.onNetworkBack()

    private val addressCache = ConcurrentHashMap<Pair<String, Pair<Int, Int>>, String>()

    private class Seen(val counts: BtcAddressCounts?, val txs: List<BtcTx>, val utxos: List<BtcIndexedUtxo>, val skipped: List<BtcSkippedTx>) {
        val used: Boolean get() = txs.isNotEmpty() || skipped.isNotEmpty()

        fun live(tip: Long): Boolean = counts == null || utxos.isNotEmpty() || skipped.isNotEmpty() ||
            txs.any { it.height == null || tip - it.height + 1 < BTC_FINAL_CONFIRMATIONS }
    }

    private val asked = ConcurrentHashMap<String, Long>()
    private val askSeq = java.util.concurrent.atomic.AtomicLong()

    private val lastRead = ConcurrentHashMap<String, Seen>()

    private val _firstReads = MutableStateFlow<Set<Long>>(emptySet())

    val firstReads: StateFlow<Set<Long>> = _firstReads

    private val readsFlow = kotlinx.coroutines.flow.MutableStateFlow(0L)

    val reads: kotlinx.coroutines.flow.StateFlow<Long> get() = readsFlow

    private fun remember(address: String, seen: Seen): Seen {
        lastRead[address] = seen
        readsFlow.update { it + 1 }
        return seen
    }

    private val locks = ConcurrentHashMap<Long, kotlinx.coroutines.sync.Mutex>()

    private fun lockOf(entry: WalletEntry) = locks.getOrPut(entry.id) { kotlinx.coroutines.sync.Mutex() }

    private fun spentOutpoints(raw: ByteArray): Set<Pair<String, Int>> = runCatching {
        var i = 6
        val n = raw[i++].toInt() and 0xff
        (0 until n).map {
            val txid = raw.copyOfRange(i, i + 32).reversedArray().joinToString("") { b -> "%02x".format(b) }
            val vout = (raw[i + 32].toInt() and 0xff) or ((raw[i + 33].toInt() and 0xff) shl 8) or ((raw[i + 34].toInt() and 0xff) shl 16) or ((raw[i + 35].toInt() and 0xff) shl 24)
            i += 36 + 1 + 4
            txid to vout
        }.toSet()
    }.getOrDefault(emptySet())

    private suspend fun pendingSpent(repo: WalletRepository): Set<Pair<String, Int>> =
        repo.activity(100).filter { it.asset == AssetId.BTC && it.raw != null && (it.status == TxStatus.SIGNED || it.status == TxStatus.UNSEEN || it.status == TxStatus.PENDING) }
            .flatMap { spentOutpoints(it.raw!!) }.toSet()

    private fun withoutSpent(utxos: Map<Pair<Int, Int>, List<BtcIndexedUtxo>>, spent: Set<Pair<String, Int>>) =
        if (spent.isEmpty()) utxos else utxos.mapValues { (_, l) -> l.filter { (it.txid to it.vout) !in spent } }

    fun addresses(xpub: String) = BtcAddresses { change, index ->
        addressCache.getOrPut(xpub to (change to index)) { FlickCore.btcAddress(net.network, xpub, change, index) }
    }

    suspend fun receiveAddresses(entry: WalletEntry): List<BtcReceiveAddress> {
        val xpub = entry.btcXpub ?: return emptyList()
        val state = wallets.btcScan(entry.id) ?: BtcScanState()
        val addrs = addresses(xpub)
        val stored = storedCounts(entry.id)
        fun row(change: Int, i: Int, marked: Boolean): BtcReceiveAddress {
            val a = addrs.at(change, i)
            val seen = lastRead[a]
            val cached = stored[a]
            val count = seen?.let { it.counts?.total ?: it.txs.size } ?: cached?.first
            val balance = if (seen != null) seen.utxos.sumOf { it.valueSat } else cached?.second
            return BtcReceiveAddress(i, a, count, balance, used = count?.let { it > 0 } ?: marked, unread = count == null, change = change == 1)
        }
        val receive = ((0..state.cursor) + state.usedReceive).distinct().sorted().map { i -> row(0, i, i in state.usedReceive) }
        val change = changeIndexes(state).map { i -> row(1, i, i in state.usedChange) }.filter { it.used }
        return receive + change
    }

    private fun changeIndexes(state: BtcScanState): List<Int> = (state.usedChange + state.nextChange).distinct().sorted()

    private val countsSaved = ConcurrentHashMap<Long, Map<String, Pair<Int, Long>>>()

    private suspend fun storedCounts(id: Long): Map<String, Pair<Int, Long>> = countsSaved[id] ?: run {
        val m = decodeCounts(WalletRepository(store, id).meta(ADDRESS_COUNTS))
        countsSaved.putIfAbsent(id, m) ?: m
    }

    private suspend fun saveCounts(entry: WalletEntry, xpub: String) {
        val state = wallets.btcScan(entry.id) ?: return
        val addrs = addresses(xpub)
        val old = storedCounts(entry.id)
        val now = HashMap<String, Pair<Int, Long>>()
        val ats = ((0..state.cursor) + state.usedReceive).distinct().map { 0 to it } + changeIndexes(state).map { 1 to it }
        for ((c, i) in ats) {
            val a = addrs.at(c, i)
            val seen = lastRead[a]
            if (seen != null) now[a] = (seen.counts?.total ?: seen.txs.size) to seen.utxos.sumOf { it.valueSat }
            else old[a]?.let { now[a] = it }
        }
        if (now == old) return
        WalletRepository(store, entry.id).putMeta(ADDRESS_COUNTS, encodeCounts(now))
        countsSaved[entry.id] = now
    }

    suspend fun receiveAddress(entry: WalletEntry): String? = wallets.btcReceive(entry.id)

    suspend fun fillReceive(entries: List<WalletEntry>): Int {
        var derived = 0
        for (e in entries) {
            val xpub = e.btcXpub ?: continue
            try {
                val stored = wallets.btcScan(e.id) ?: continue
                derived += persist(e.id, xpub, stored.copy(receiveCursor = maxOf(stored.cursor, stored.usedNext)), stored)
            } catch (c: kotlin.coroutines.cancellation.CancellationException) {
                throw c
            } catch (x: Exception) {
                if (Diag.on) Diag.trace("btc fill-receive wallet=${e.id} result=error ${x.javaClass.simpleName}; receive stays closed until a read stores one")
            }
        }
        return derived
    }

    private val issuedSaved = ConcurrentHashMap<Long, MutableSet<Pair<Int, Int>>>()

    private fun wanted(state: BtcScanState): Set<Pair<Int, Int>> =
        ((0..state.cursor) + state.usedReceive + state.shownReceive).mapTo(HashSet()) { 0 to it } + state.usedChange.map { 1 to it }

    private suspend fun persist(id: Long, xpub: String, state: BtcScanState, stored: BtcScanState?): Int {
        val known = issuedSaved[id]?.takeIf { wallets.btcIssuedCount(id) >= it.size }
            ?: ConcurrentHashMap.newKeySet<Pair<Int, Int>>().apply { addAll(wallets.btcIssuedIndexes(id)) }.also { issuedSaved[id] = it }
        val missing = (wanted(state) - known).sortedWith(compareBy({ it.first }, { it.second }))
        val scanChanged = stored == null || state.copy(receiveCursor = 0) != stored.copy(receiveCursor = 0)
        val moved = state.cursor > (stored?.receiveCursor ?: 0)
        if (!scanChanged && missing.isEmpty() && !moved) return 0
        val addrs = addresses(xpub)
        wallets.saveBtcState(
            id,
            state.takeIf { scanChanged },
            missing.map { (branch, i) -> BtcIssued(branch, i, addrs.at(branch, i)) },
            if (moved) state.cursor to addrs.at(0, state.cursor) else null,
        )
        known += missing
        return missing.size
    }

    fun repository(entry: WalletEntry): WalletRepository? {
        val a = entry.btcAddress ?: return null
        return WalletRepository(store, entry.id).also { it.address = a }
    }

    private class Read(val state: BtcScanState, val own: Map<String, Pair<Int, Int>>, val txs: List<BtcTx>, val utxos: Map<Pair<Int, Int>, List<BtcIndexedUtxo>>, val tip: Long, val skipped: List<BtcSkippedTx>) {
        val complete: Boolean get() = skipped.isEmpty()
    }

    private suspend fun quickRead(entry: WalletEntry, xpub: String, tip: Long): Read? {
        val stored = wallets.btcScan(entry.id) ?: return null
        if (stored.fullScanAt == null || !stored.needsFullScan || stored.probeFirst) return null
        val addrs = addresses(xpub)
        val watched = BtcScanner(indexer, addrs).watched(stored)
        persist(entry.id, xpub, stored, stored)
        val own = watched.associateBy { (c, i) -> addrs.at(c, i) }
        val txs = ArrayList<BtcTx>()
        val skipped = ArrayList<BtcSkippedTx>()
        val utxos = HashMap<Pair<Int, Int>, List<BtcIndexedUtxo>>()
        for ((address, at) in own) {
            val h = indexer.history(address)
            txs += h.txs
            skipped += h.skipped
            utxos[at] = indexer.utxos(address)
        }
        return Read(stored, own, txs, utxos, tip, skipped.distinctBy { it.id })
    }

    private suspend fun save(repo: WalletRepository, r: Read, order: ReadOrder? = null) {
        recordSkips(repo, r)
        val own = r.own.keys
        val utxos = withoutSpent(r.utxos, pendingSpent(repo))
        val rows = BtcLedger.rows(r.txs, own, r.tip, now())
        val balance = BtcLedger.balance(utxos, r.txs, own, complete = r.complete)
        val t = now()
        if (order == null) repo.saveBtcSync(rows, balance.spendableSat, balance.receivingSat, t)
        else {
            val saved = store.commit(order, repo.walletId, r.tip) { turn -> repo.saveBtcSync(rows, balance.spendableSat, balance.receivingSat, t, turn) }
            if (saved == Disposition.WRITTEN) clearSkips(repo, r)
        }
    }

    private suspend fun recordSkips(repo: WalletRepository, r: Read) {
        if (r.complete) return
        val known = HistorySkips.all(repo, ChainKind.BTC, net.network).map { it.id }.toSet()
        for (s in r.skipped) {
            if (s.id in known) continue
            if (!HistorySkips.record(repo, ChainKind.BTC, net.network, s.id, HistorySkips.Reason.UNREADABLE, now())) {
                throw BtcIndexerException(SKIPS_FULL, serverError = true)
            }
        }
    }

    private suspend fun clearSkips(repo: WalletRepository, r: Read) {
        val written = r.txs.map { it.txid }.toSet()
        HistorySkips.all(repo, ChainKind.BTC, net.network).filter { r.complete || it.id in written }
            .forEach { HistorySkips.clear(repo, ChainKind.BTC, net.network, it.id) }
    }

    private suspend fun fullScan(entry: WalletEntry, scanner: BtcScanner, early: Boolean = false): BtcScanState {
        val repo = WalletRepository(store, entry.id)
        val from = BtcScanProgress.decode(repo.meta(SCAN_PROGRESS)) ?: BtcScanProgress.START
        val btcRepo = if (early) repository(entry) else null
        var total = if (btcRepo != null) from.found.values.toList() else null
        if (btcRepo != null) _firstReads.update { it + entry.id }
        val state = scanner.fullScan(now(), from) {
            repo.putMeta(SCAN_PROGRESS, it.encode())
            if (btcRepo != null && it.found.values.toList() != total) { total = it.found.values.toList(); saveEarly(btcRepo, it.found.values) }
        }
        repo.deleteMeta(SCAN_PROGRESS)
        return state
    }

    private suspend fun saveEarly(repo: WalletRepository, found: Collection<BtcAddressBalance>) {
        val spendable = found.sumOf { it.confirmedSat + minOf(it.mempoolSat, 0) }.coerceAtLeast(0)
        val receiving = found.sumOf { maxOf(it.mempoolSat, 0) }
        repo.saveBtcSync(emptyList(), spendable, receiving, now())
    }

    private suspend fun readAddress(address: String, incremental: Boolean, known: Boolean = true): Seen {
        asked[address] = askSeq.incrementAndGet()
        val counts = if (indexer.hasCounts) indexer.counts(address) else null
        lastRead[address]?.takeIf { incremental && counts != null && it.counts == counts }?.let { return it }
        if (!known && counts != null && counts.total == 0 && lastRead[address]?.used != true) return remember(address, Seen(counts, emptyList(), emptyList(), emptyList()))
        val h = indexer.history(address)
        val txs = h.txs
        val confirmed = txs.count { it.height != null }
        val agrees = h.complete && counts != null && txs.count { it.height == null } == counts.mempool &&
            (confirmed == counts.chain || (counts.chain > HISTORY_CONFIRMED && confirmed >= HISTORY_CONFIRMED))
        return remember(address, Seen(counts.takeIf { agrees }, txs, indexer.utxos(address), h.skipped))
    }

    private suspend fun read(entry: WalletEntry, xpub: String, knownTip: Long? = null, incremental: Boolean = false): Read {
        val addrs = addresses(xpub)
        val scanner = BtcScanner(indexer, addrs)
        val stored = wallets.btcScan(entry.id)
        var state = when {
            stored != null && stored.probeFirst ->
                (if (indexer.txCount(addrs.at(0, 0)) == 0 && indexer.txCount(addrs.at(1, 0)) == 0) BtcScanState.createdEmpty(now())
                else fullScan(entry, scanner)).keeping(stored)
            stored == null || stored.needsFullScan -> fullScan(entry, scanner, early = stored?.fullScanAt == null).keeping(stored)
            else -> scanner.extend(stored)
        }
        if (stored == null || stored.needsFullScan || stored.probeFirst) state = state.advanced(BtcScanState.reach(state.usedReceive))
        var saved = stored
        if (state != saved) persist(entry.id, xpub, state, saved).also { saved = state }
        val tip = knownTip ?: checked(indexer.tipHeight())
        val seen = LinkedHashMap<Pair<Int, Int>, Seen>()
        var rotate = if (incremental && stored != null && !stored.needsFullScan && !stored.probeFirst) ROTATE else 0
        fun marked(at: Pair<Int, Int>) = if (at.first == 0) at.second in state.usedReceive || at.second in state.shownReceive else at.second in state.usedChange
        for (pass in 0 until MAX_PASSES) {
            val open = scanner.open(state)
            val todo = scanner.watched(state).filter { it !in seen }
            val (ask, rest) = todo.partition { at ->
                val last = lastRead[addrs.at(at.first, at.second)]
                at in open || last == null || last.live(tip) || (!last.used && marked(at))
            }
            val ahead = scanner.ahead(state).map { 0 to it }.filter { it !in seen }
            val turn = (rest + ahead).sortedWith(compareBy<Pair<Int, Int>>({ asked[addrs.at(it.first, it.second)] ?: Long.MIN_VALUE }, { it.first }, { it.second })).take(rotate)
            rotate -= turn.size
            val wanted = ask + rest.filter { it in turn }
            val permits = kotlinx.coroutines.sync.Semaphore(READ_PARALLEL)
            val got = kotlinx.coroutines.coroutineScope {
                wanted.map { at -> async { permits.withPermit { readAddress(addrs.at(at.first, at.second), incremental, known = marked(at)) } } }.awaitAll()
            }
            wanted.forEachIndexed { k, at -> seen[at] = got[k] }
            for (at in rest) if (at !in seen) seen[at] = lastRead.getValue(addrs.at(at.first, at.second))
            for (at in ahead.filter { it in turn }) {
                val a = addrs.at(0, at.second)
                asked[a] = askSeq.incrementAndGet()
                val n = indexer.txCount(a)
                if (n == 0 && indexer.hasCounts) remember(a, Seen(BtcAddressCounts(0, 0), emptyList(), emptyList(), emptyList()))
                else if (n > 0) seen[at] = readAddress(a, incremental = false, known = false)
            }
            val found = seen.filter { (at, s) -> at.first == 0 && s.used }.keys.map { it.second }
            val top = found.maxOrNull()
            val basis = if (top == null || seen.getValue(0 to top).txs.any { it.height != null }) found else found - top
            val next = state.copy(usedReceive = state.usedReceive + found).advanced(BtcScanState.reach(basis))
            if (next.cursor == state.cursor) { state = next; break }
            if (pass == MAX_PASSES - 1) break
            state = next
        }
        val shown = stored?.receiveCursor ?: 0
        if (state.cursor > shown && shown !in state.usedReceive) state = state.copy(shownReceive = state.shownReceive + shown)
        persist(entry.id, xpub, state, saved)
        val own = seen.keys.associateBy { (c, i) -> addrs.at(c, i) }
        val txs = seen.values.flatMap { it.txs }
        val utxos = seen.mapValues { it.value.utxos }
        return Read(state, own, txs, utxos, tip, seen.values.flatMap { it.skipped }.distinctBy { it.id })
    }

    suspend fun sync(entry: WalletEntry): Long? = kotlinx.coroutines.withContext(BtcRequestOwner(entry.id, send = kotlin.coroutines.coroutineContext[BtcRequestOwner]?.send == true)) {
        var ok = false
        try {
            beforeLock(send = kotlin.coroutines.coroutineContext[BtcRequestOwner]?.send == true)
            syncLocked(entry).also { ok = true }
        } finally {
            if (log != null && requests != null) log.invoke("wallet=${entry.id} ${if (ok) "ok" else "failed"} " + requests.take(entry.id).entries.joinToString(" ") { "${it.key}=${it.value}" })
        }
    }

    private suspend fun beforeLock(send: Boolean) {
        val busy = indexer.busyForMs()
        if (busy <= 0) return
        if (send && busy <= SEND_WAIT_MS) kotlinx.coroutines.delay(busy)
        else throw BtcIndexerException("HTTP 429 (held)", retryAfterMs = busy)
    }

    private suspend fun readSingle(address: String, tip: Long, incremental: Boolean): Read {
        val seen = readAddress(address, incremental, known = true)
        val at = 0 to 0
        return Read(BtcScanState(), mapOf(address to at), seen.txs, mapOf(at to seen.utxos), tip, seen.skipped.distinctBy { it.id })
    }

    private suspend fun syncSingle(entry: WalletEntry, repo: WalletRepository, order: ReadOrder): Long {
        val address = requireNotNull(entry.btcAddress)
        val tip = checked(indexer.tipHeight())
        val r = readSingle(address, tip, incremental = true)
        save(repo, r, order)
        _firstReads.update { it - entry.id }
        dropVanished(repo, r.txs.map { it.txid }.toSet() + r.skipped.map { it.id })
        return r.tip
    }

    private suspend fun syncLocked(entry: WalletEntry): Long? = lockOf(entry).withLock {
        val order = checkNotNull(kotlin.coroutines.coroutineContext[ReadOrder])
        val repo = repository(entry) ?: return@withLock null
        if (entry.watch && entry.btcXpub == null) return@withLock syncSingle(entry, repo, order)
        val xpub = entry.btcXpub ?: return@withLock null
        val tip = checked(indexer.tipHeight())
        quickRead(entry, xpub, tip)?.let { save(repo, it) }
        val r = try {
            read(entry, xpub, tip, incremental = true)
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { runCatching { saveCounts(entry, xpub) } }
        }
        save(repo, r, order)
        _firstReads.update { it - entry.id }
        dropVanished(repo, r.txs.map { it.txid }.toSet() + r.skipped.map { it.id })
        if (r.complete) PendingTracker(BtcProbe(repo, r.txs.map { it.txid }.toSet()), BtcPending(entry, repo, now())).run()
        r.tip
    }

    private suspend fun dropVanished(repo: WalletRepository, listed: Set<String>) {
        val gone = BtcDropCheck.gone(indexer, BtcDropCheck.RepoRows(repo), listed)
        if (gone.isNotEmpty()) repo.removeBtcPending(gone)
    }

    private class BtcProbe(private val repo: WalletRepository, private val listed: Set<String>) : PendingProbe {
        override suspend fun watched() = repo.activity(50).filter { it.asset == AssetId.BTC && it.raw != null && it.status in TxMoves.IN_FLIGHT }

        override suspend fun check(rows: List<TxRow>): Map<String, TxVerdict> =
            rows.associate { it.hash to if (it.hash in listed) TxVerdict.Known else TxVerdict.Unknown }
    }

    private inner class BtcPending(entry: WalletEntry, repo: WalletRepository, private val t: Long) : PendingTracker.Chain {
        private val own = ownSends(entry, repo, resend = true)

        override fun skip(row: TxRow) = inFlight[row.hash]?.let { t - it < IN_FLIGHT_MS } == true

        override suspend fun recheck(row: TxRow) = own.recheck(row)

        override suspend fun resend(check: Rebroadcast.Check.Ready) {
            own.broadcast(check.tx, unanswered = null)
        }
    }

    private fun ownSends(entry: WalletEntry, repo: WalletRepository, resend: Boolean = false) = OwnSends(repo, BtcOwn(entry, repo, resend), now)

    private inner class BtcOwn(
        private val entry: WalletEntry,
        private val repo: WalletRepository,
        private val resend: Boolean,
    ) : OwnSends.Chain<BtcIndexer> {
        override val planPrefix = WalletRepository.BTC_PLAN_PREFIX
        override val unplannedRows = true
        override val negativeNeeds = NEGATIVE_NEEDS

        override suspend fun verify(row: TxRow, planText: String): CheckedTx {
            if (row.direction != Direction.OUT || row.logIndex != -1L || row.asset != AssetId.BTC) throw CoreFailure.SignedTxMismatch("row")
            val raw = row.raw ?: throw CoreFailure.SignedTxMismatch("raw")
            val plan = BtcPlanText.decode(planText, entry, net.network) ?: throw CoreFailure.SignedTxMismatch("plan")
            if (plan.accountXpub != entry.btcXpub) throw CoreFailure.SignedTxMismatch("account")
            return CheckedTx.verified(net.network, plan.core(), row.hash, raw)
        }

        override suspend fun sendFirst(tx: CheckedTx): OwnSends.First<BtcIndexer>? = try {
            OwnSends.First(if (names(indexer.broadcast(tx.rawHex), tx)) OwnSends.Answer.Taken else OwnSends.Answer.Refused(false, ANOTHER_TXID), ::emptyList)
        } catch (e: BtcIndexerException) {
            val answer = when {
                alreadyKnown(e) -> OwnSends.Answer.Taken
                refusedForGood(repo, tx.raw, e) -> OwnSends.Answer.Refused(true, e.message)
                else -> OwnSends.Answer.Refused(false, e.message)
            }
            OwnSends.First(answer) { BtcRefusalCheck.witnesses(indexer, e.host) }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (resend) null else throw e
        }

        override suspend fun sendTo(provider: BtcIndexer, tx: CheckedTx): OwnSends.Answer? = try {
            if (names(provider.broadcast(tx.rawHex), tx)) OwnSends.Answer.Taken else null
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (x: BtcIndexerException) {
            when {
                alreadyKnown(x) -> OwnSends.Answer.Taken
                refusedForGood(repo, tx.raw, x) -> OwnSends.Answer.Refused(true, x.message)
                else -> null
            }
        } catch (x: Exception) {
            if (Diag.on) Diag.trace("btc send-to result=error ${x.javaClass.simpleName}; no answer from this server")
            null
        }

        private fun names(answered: String, tx: CheckedTx) = answered.isEmpty() || answered.equals(tx.hash, ignoreCase = true)
    }

    private fun alreadyKnown(e: BtcIndexerException) = e.message?.contains("already", ignoreCase = true) == true || e.message?.contains("txn-already", ignoreCase = true) == true

    private fun missingInputs(e: BtcIndexerException): Boolean {
        val m = e.message ?: return false
        return m.contains("missingorspent", ignoreCase = true) || m.contains("missing-inputs", ignoreCase = true) || m.contains("missing inputs", ignoreCase = true)
    }

    private suspend fun refusedForGood(repo: WalletRepository, raw: ByteArray, e: BtcIndexerException): Boolean {
        if (!e.rejected || alreadyKnown(e)) return false
        if (!missingInputs(e)) return true
        val parents = spentOutpoints(raw).map { it.first }.toSet()
        return repo.activity(100).none { it.asset == AssetId.BTC && it.hash in parents && (it.status == TxStatus.SIGNED || it.status == TxStatus.UNSEEN || it.status == TxStatus.PENDING) }
    }

    suspend fun spendable(entry: WalletEntry): BtcSpendable = kotlinx.coroutines.withContext(BtcRequestOwner(entry.id, send = true)) {
        beforeLock(send = true)
        spendableLocked(entry)
    }

    private suspend fun spendableLocked(entry: WalletEntry): BtcSpendable = lockOf(entry).withLock {
        val xpub = requireNotNull(entry.btcXpub)
        val r = read(entry, xpub)
        if (!r.complete) throw BtcIndexerException(UNREADABLE_HISTORY, serverError = true)
        val repo = requireNotNull(repository(entry))
        val utxos = withoutSpent(r.utxos, pendingSpent(repo))
        BtcSpendable(BtcLedger.coins(utxos, r.txs, r.own.keys), r.state.nextChange, indexer.feeEstimates())
    }

    private val inFlight = ConcurrentHashMap<String, Long>()

    suspend fun storeSigned(entry: WalletEntry, plan: BtcSendPlan, signed: Signed) =
        kotlinx.coroutines.withContext(BtcRequestOwner(entry.id, send = true)) {
            lockOf(entry).withLock {
                val repo = requireNotNull(repository(entry))
                if (plan.changeSat > 0) {
                    val stored = wallets.btcScan(entry.id)
                    val s = stored ?: BtcScanState()
                    persist(entry.id, requireNotNull(entry.btcXpub), s.copy(usedChange = s.usedChange + plan.changeIndex, nextChange = maxOf(s.nextChange, plan.changeIndex + 1)), stored)
                }
                inFlight[signed.id] = now()
                ownSends(entry, repo).storeSigned(
                    signed, AssetId.BTC, plan.to, java.math.BigInteger.valueOf(plan.amountSat), java.math.BigInteger.valueOf(plan.feeSat), BtcPlanText.encode(plan),
                )
            }
        }

    suspend fun checked(entry: WalletEntry, txid: String, signed: Signed?): CheckedTx? {
        val repo = repository(entry) ?: throw CoreFailure.SignedTxMismatch("row")
        return ownSends(entry, repo).checked(txid, signed)
    }

    suspend fun broadcast(entry: WalletEntry, tx: CheckedTx): BroadcastResult = kotlinx.coroutines.withContext(BtcRequestOwner(entry.id, send = true)) {
        lockOf(entry).withLock {
            val repo = requireNotNull(repository(entry))
            try {
                ownSends(entry, repo).broadcast(tx, OwnSends.Unanswered(TxMoves.UNSENT, withError = true))
            } finally {
                inFlight.remove(tx.hash)
            }
        }
    }

    suspend fun feeEstimates(): Map<Int, Double> = indexer.feeEstimates()
}
