package app.flickwallet.data.chain.solana

import kotlinx.coroutines.*
import app.flickwallet.core.ChainKind
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.json.*
import app.flickwallet.data.rpc.*
import app.flickwallet.data.send.*
import app.flickwallet.data.store.*
import app.flickwallet.data.sync.*

private const val DEPOSIT = "hist_sol_deposit_"

internal fun accountDeposit(meta: JsonValue) = runCatching {
    val before = meta["preBalances"].arr.first().number().toBigInteger()
    val after = meta["postBalances"].arr.first().number().toBigInteger()
    (before - after - meta["fee"].number().toBigInteger()).takeIf { it.signum() >= 0 }
}.getOrNull()

class SolanaChainSync(
    reader: SolanaSync, entries: suspend () -> List<WalletEntry>, scope: CoroutineScope, clock: Clock, pollMs: Long = reader.pollMs, seat: ReadSeat,
) : MailboxChain(reader, entries, scope, clock, pollMs, seat.installation)

class SolanaSync(
    val client: SolanaClient, private val store: Store, internal val clock: Clock,
    private val address: suspend (Long) -> String?,
) : WalletReader {
    val history = SolanaHistory(this)
    override val jobKind = "solana"
    override val noKeyError = "No Solana key"
    override val pollMs = 30_000L
    override fun onNetworkBack() = client.pool.onNetworkBack()
    override suspend fun reads(wallet: WalletEntry) = address(wallet.id) != null
    suspend fun repository(id: Long) = address(id)?.let { a -> WalletRepository(store, id, checkWalletExists = true).also { it.address = a } }

    suspend fun tokenDeposit(walletId: Long, row: TxRow): java.math.BigInteger? {
        val repo = repository(walletId) ?: return null
        val value = when (row.status) {
            TxStatus.CONFIRMED, TxStatus.FINAL -> repo.meta(DEPOSIT + row.hash)?.toBigIntegerOrNull()
            else -> null
        }
        return value?.takeIf { it.signum() > 0 }
    }

    override suspend fun sync(wallet: WalletEntry): Long? {
        val order = checkNotNull(currentCoroutineContext()[ReadOrder])
        val repo = repository(wallet.id) ?: return null
        val read = client.accounts(repo.address, own = true)
        val rows = read.balances.map { (asset, units) -> BalanceRow(asset, units, read.slot, clock.nowMs()) }
        var previous = 0L
        store.commit(order, repo.walletId, read.slot) { turn -> previous = repo.saveChainBalances(rows, read.slot, turn) ?: 0 }
        val pending = Pending(repo)
        PendingTracker(pending, pending).run()
        val seen = mutableSetOf<String>()
        var failed: Exception? = null
        for (stream in client.addresses(repo.address).values) {
            try { history.page(repo, stream, null, seen, false) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (failed == null) failed = e }
        }
        try { history.retrySkips(repo) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        failed?.let { throw it }
        return maxOf(previous, read.slot)
    }

    private inner class Pending(val repo: WalletRepository) : PendingProbe, PendingTracker.Chain {
        private val own = client.own(repo)
        override suspend fun watched() = (repo.watched() + repo.recentEndedSolana(clock.nowMs() - 86_400_000))
            .filter { it.asset.chain == ChainKind.SOLANA && it.raw != null && it.direction == Direction.OUT }
            .distinctBy { it.hash }

        override suspend fun check(rows: List<TxRow>): Map<String, TxVerdict> {
            val ids = JsonValue.Arr(rows.map { jStr(it.hash) })
            val query = RpcCall("getSignatureStatuses", listOf(ids, jObj("searchTransactionHistory" to jBool(true))))
            val answers = client.pool.batchEach(listOf(RpcCall("getBlockHeight", listOf(finalized)), query))
                .mapNotNull { pair ->
                    val height = (pair?.firstOrNull() as? RpcResult.Ok)?.value?.number() ?: return@mapNotNull null
                    val statuses = (pair.last() as? RpcResult.Ok)?.value?.get("value")?.arr ?: return@mapNotNull null
                    if (statuses.size != rows.size) null else height to statuses
                }
            if (answers.isEmpty()) return emptyMap()
            client.noteHeight(answers.minOf { it.first })
            val result = mutableMapOf<String, TxVerdict>()
            for ((i, row) in rows.withIndex()) {
                val found = answers.map { it.second[i] }.filterNot { it.isNull }
                if (found.isEmpty()) {
                    val text = repo.meta(SOL_PLAN + row.hash) ?: continue
                    val last = runCatching { StoredSolana.decode(text).lastHeight }.getOrNull() ?: continue
                    val min = answers.minOf { it.first }
                    if (answers.size >= 2 && min > last) result[row.hash] = TxVerdict.Expired(min)
                    else if (answers.all { it.first <= last }) result[row.hash] = TxVerdict.Unknown
                    continue
                }
                val final = found.any { it["confirmationStatus"].stringOrNull == "finalized" }
                if (!final && found.none { it["confirmationStatus"].stringOrNull == "confirmed" }) continue
                try {
                    val tx = client.transaction(row.hash, final)
                    if (tx.isNull || tx["transaction"]["signatures"].arr.first().string != row.hash) continue
                    val meta = tx["meta"]
                    val err = meta.obj["err"] ?: continue
                    val ok = err == JsonValue.Null
                    if (!ok && (found.size < 2 || found.any {
                            it["confirmationStatus"].stringOrNull !in setOf("confirmed", "finalized") || it.obj["err"] != err
                        })) continue
                    if (ok && row.asset != AssetId.SOL) {
                        val plan = repo.meta(SOL_PLAN + row.hash)?.let { runCatching { StoredSolana.decode(it) }.getOrNull() }
                        if (plan?.core?.create == true) accountDeposit(meta)?.let { repo.putMeta(DEPOSIT + row.hash, it.toString()) }
                    }
                    result[row.hash] = TxVerdict.Included(tx["slot"].number(), ok, meta["fee"].number().toBigInteger(),
                        if (ok) null else "Transfer failed", final, tx["blockTime"].takeUnless { it.isNull }?.number()?.times(1000))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    continue
                }
            }
            return result
        }

        override suspend fun included(row: TxRow, verdict: TxVerdict) {
            if (verdict !is TxVerdict.Included) return
            val status = when {
                !verdict.ok -> TxStatus.FAILED
                verdict.final -> TxStatus.FINAL
                else -> TxStatus.CONFIRMED
            }
            repo.setOwnIncluded(row.hash, status, verdict.height, verdict.timeMs, requireNotNull(verdict.fee), verdict.error, clock.nowMs())
        }
        override suspend fun expired(row: TxRow, verdict: TxVerdict.Expired) {
            repo.setOwnStatus(row.hash, TxStatus.EXPIRED, "Blockhash expired", clock.nowMs(), TxMoves.EXPIRE_FROM)
        }
        override suspend fun recheck(row: TxRow) = own.recheck(row)
        override suspend fun resend(check: Rebroadcast.Check.Ready) { own.broadcast(check.tx, unanswered) }
    }
}
