package app.flickwallet.data.btc

import java.util.concurrent.ConcurrentHashMap
import app.flickwallet.core.CoreFailure
import app.flickwallet.core.FlickCore
import app.flickwallet.data.rpc.BroadcastResult
import app.flickwallet.data.send.CheckedTx
import app.flickwallet.data.send.OwnSends
import app.flickwallet.data.send.PendingProbe
import app.flickwallet.data.send.PendingTracker
import app.flickwallet.data.send.Rebroadcast
import app.flickwallet.data.send.TxMoves
import app.flickwallet.data.send.TxVerdict
import app.flickwallet.core.Network
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletRepository
import app.flickwallet.data.store.Wallets
import kotlinx.coroutines.sync.withLock
import app.flickwallet.data.net.HeadTracker
import app.flickwallet.data.net.HostCaps
import app.flickwallet.data.net.RateWindow
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.sync.ReadOrder
import app.flickwallet.data.sync.commit

import app.flickwallet.core.Signed
data class BtcNetwork(
    val network: Network,
    val indexerUrl: String,
    val fallbackIndexerUrl: String? = null,
    val slots: Int = SLOTS,
    val serverCaps: HostCaps = SERVER_CAPS,
    val windows: Map<String, RateWindow> = WINDOWS,
) {
    fun gate(): BtcRequestGate = BtcRequestGate(slots, serverCaps, windows = windows)

    fun indexer(servers: BtcServers? = null, gate: BtcRequestGate? = null): BtcIndexer {
        val page: (suspend (String) -> Unit)? = gate?.let { g -> { host -> g.token(kotlin.coroutines.coroutineContext[BtcRequestOwner], host, "txs page") } }
        fun one(url: String): BtcIndexer = EsploraIndexer(url, nextPage = page).let { if (servers != null) MeasuredIndexer(it, servers) else it }.let { if (gate != null) GatedIndexer(it, gate) else it }
        return fallbackIndexerUrl?.let { FailoverIndexer(one(indexerUrl), one(it), hasBudget = gate?.let { g -> g::hasBudget }) } ?: one(indexerUrl)
    }

    companion object {
        const val SLOTS = 2

        val SERVER_CAPS = HostCaps(ratePerSecond = 1.0, burst = 10)

        val WINDOWS: Map<String, RateWindow> = mapOf("blockstream.info" to RateWindow(600, RateWindow.HOUR_MS))

        val MAINNET = BtcNetwork(Network.MAINNET, "https://mempool.space/api", fallbackIndexerUrl = "https://blockstream.info/api")
        val TESTNET = BtcNetwork(Network.TESTNET, "https://mempool.space/testnet4/api")
        fun of(network: Network) = if (network == Network.MAINNET) MAINNET else TESTNET
    }
}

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

        private const val HISTORY_CONFIRMED = 200

        const val SEND_WAIT_MS = 10_000L

        private const val BLOCK_MS = 600_000L

        private const val MAX_AHEAD_BLOCKS = 1_000L

        const val TIP_AHEAD = "tip ahead of the network"

        const val IN_FLIGHT_MS = 120_000L

        const val NEGATIVE_NEEDS = 2

        private const val ANOTHER_TXID = "the server answered another transaction id"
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

    private class Seen(val counts: BtcAddressCounts?, val txs: List<BtcTx>, val utxos: List<BtcIndexedUtxo>)

    private val lastRead = ConcurrentHashMap<String, Seen>()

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

    fun repository(entry: WalletEntry): WalletRepository? {
        val a = entry.btcAddress ?: return null
        return WalletRepository(store, entry.id).also { it.address = a }
    }

    private class Read(val state: BtcScanState, val own: Map<String, Pair<Int, Int>>, val txs: List<BtcTx>, val utxos: Map<Pair<Int, Int>, List<BtcIndexedUtxo>>, val tip: Long)

    private suspend fun quickRead(entry: WalletEntry, xpub: String, tip: Long): Read? {
        val stored = wallets.btcScan(entry.id) ?: return null
        if (stored.fullScanAt == null || !stored.needsFullScan || stored.probeFirst) return null
        val addrs = addresses(xpub)
        val watched = BtcScanner(indexer, addrs).watched(stored)
        val own = watched.associateBy { (c, i) -> addrs.at(c, i) }
        val txs = ArrayList<BtcTx>()
        val utxos = HashMap<Pair<Int, Int>, List<BtcIndexedUtxo>>()
        for ((address, at) in own) {
            txs += indexer.txs(address)
            utxos[at] = indexer.utxos(address)
        }
        return Read(stored, own, txs, utxos, tip)
    }

    private suspend fun save(repo: WalletRepository, r: Read, order: ReadOrder? = null) {
        val own = r.own.keys
        val utxos = withoutSpent(r.utxos, pendingSpent(repo))
        val rows = BtcLedger.rows(r.txs, own, r.tip, now())
        val balance = BtcLedger.balance(utxos, r.txs, own)
        val t = now()
        if (order == null) repo.saveBtcSync(rows, balance.spendableSat, balance.receivingSat, t)
        else store.commit(order, repo.walletId, r.tip) { turn -> repo.saveBtcSync(rows, balance.spendableSat, balance.receivingSat, t, turn) }
    }

    private suspend fun fullScan(entry: WalletEntry, scanner: BtcScanner): BtcScanState {
        val repo = WalletRepository(store, entry.id)
        val from = BtcScanProgress.decode(repo.meta(SCAN_PROGRESS)) ?: BtcScanProgress.START
        val state = scanner.fullScan(now(), from) { repo.putMeta(SCAN_PROGRESS, it.encode()) }
        repo.deleteMeta(SCAN_PROGRESS)
        return state
    }

    private suspend fun readAddress(address: String, incremental: Boolean): Seen {
        val counts = if (indexer.hasCounts) indexer.counts(address) else null
        lastRead[address]?.takeIf { incremental && counts != null && it.counts == counts }?.let { return it }
        val txs = indexer.txs(address)
        val confirmed = txs.count { it.height != null }
        val agrees = counts != null && txs.count { it.height == null } == counts.mempool &&
            (confirmed == counts.chain || (counts.chain > HISTORY_CONFIRMED && confirmed >= HISTORY_CONFIRMED))
        return Seen(counts.takeIf { agrees }, txs, indexer.utxos(address)).also { lastRead[address] = it }
    }

    private suspend fun read(entry: WalletEntry, xpub: String, knownTip: Long? = null, incremental: Boolean = false): Read {
        val addrs = addresses(xpub)
        val scanner = BtcScanner(indexer, addrs)
        val stored = wallets.btcScan(entry.id)
        val state = when {
            stored != null && stored.probeFirst ->
                if (indexer.txCount(addrs.at(0, 0)) == 0 && indexer.txCount(addrs.at(1, 0)) == 0) BtcScanState.createdEmpty(now())
                else fullScan(entry, scanner)
            stored == null || stored.needsFullScan -> fullScan(entry, scanner)
            else -> scanner.extend(stored)
        }
        if (state != stored) wallets.saveBtcScan(entry.id, state)
        val watched = scanner.watched(state)
        val own = watched.associateBy { (c, i) -> addrs.at(c, i) }
        val txs = ArrayList<BtcTx>()
        val utxos = HashMap<Pair<Int, Int>, List<BtcIndexedUtxo>>()
        for ((address, at) in own) {
            val a = readAddress(address, incremental)
            txs += a.txs
            utxos[at] = a.utxos
        }
        return Read(state, own.mapValues { it.value }, txs, utxos, knownTip ?: checked(indexer.tipHeight()))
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

    private suspend fun syncLocked(entry: WalletEntry): Long? = lockOf(entry).withLock {
        val order = checkNotNull(kotlin.coroutines.coroutineContext[ReadOrder])
        val xpub = entry.btcXpub ?: return@withLock null
        val repo = repository(entry) ?: return@withLock null
        val tip = checked(indexer.tipHeight())
        quickRead(entry, xpub, tip)?.let { save(repo, it) }
        val r = read(entry, xpub, tip, incremental = true)
        save(repo, r, order)
        PendingTracker(BtcProbe(repo, r.txs.map { it.txid }.toSet()), BtcPending(entry, repo, now())).run()
        r.tip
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
            OwnSends.First(answer) { indexer.members.filter { e.host == null || it.host != e.host }.takeIf { indexer.members.size > 1 } ?: emptyList() }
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
        } catch (_: Exception) {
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
        val repo = requireNotNull(repository(entry))
        val utxos = withoutSpent(r.utxos, pendingSpent(repo))
        BtcSpendable(BtcLedger.coins(utxos, r.txs, r.own.keys), r.state.nextChange, indexer.feeEstimates())
    }

    private val inFlight = ConcurrentHashMap<String, Long>()

    suspend fun storeSigned(entry: WalletEntry, plan: BtcSendPlan, signed: Signed) =
        kotlinx.coroutines.withContext(BtcRequestOwner(entry.id, send = true)) {
            lockOf(entry).withLock {
                val repo = requireNotNull(repository(entry))
                inFlight[signed.id] = now()
                ownSends(entry, repo).storeSigned(
                    signed, AssetId.BTC, plan.to, java.math.BigInteger.valueOf(plan.amountSat), java.math.BigInteger.valueOf(plan.feeSat), BtcPlanText.encode(plan),
                )
                if (plan.changeSat > 0) {
                    val s = wallets.btcScan(entry.id) ?: BtcScanState()
                    wallets.saveBtcScan(entry.id, s.copy(usedChange = s.usedChange + plan.changeIndex, nextChange = maxOf(s.nextChange, plan.changeIndex + 1)))
                }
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
