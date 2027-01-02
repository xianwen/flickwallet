package app.flickwallet.data.sync

import app.flickwallet.data.eth.EvmSendReads
import app.flickwallet.data.live.FinalityEvidence
import app.flickwallet.data.model.Hex
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.rpc.RpcException
import app.flickwallet.data.rpc.RpcResult
import app.flickwallet.data.store.WalletRepository

class FinalityPass internal constructor(
    private val reads: EvmSendReads,
    private val repoFor: (Long) -> WalletRepository,
    private val clock: Clock,
    private val provider: FinalityRpc,
    private val onReorg: (walletId: Long) -> Unit = {},
) {
    private val chain = reads.net.native.chain
    private class FinalizedRead(val height: Long?, val endpoints: String, val outcome: String, val reason: String?)
    private class CanonicalRead(val hash: String?, val endpoints: String, val outcome: String, val reason: String?)

    private suspend fun readFinalized(): FinalizedRead {
        val hosts = ArrayList<String>()
        var last = "unavailable"
        provider.confirm(reads.finalizedCall()) { host, answer ->
            hosts += host
            val result = answer.getOrElse {
                last = failureReason(it)
                return@confirm null
            }
            when (result) {
                is RpcResult.Err -> last = "RPC ${result.code}"
                is RpcResult.Ok -> {
                    if (result.value.isNull) {
                        last = "null"
                    } else {
                        val height = runCatching { Hex.quantityLong(result.value["number"].string) }.getOrNull()
                        if (height != null) return@confirm FinalizedRead(height, hosts.joinToString(" → "), "ok $height", null)
                        last = "bad response"
                    }
                }
            }
            null
        }?.let { return it }
        return FinalizedRead(null, hosts.joinToString(" → ").ifEmpty { "none" }, last, last)
    }

    private suspend fun readCanonical(block: Long): CanonicalRead {
        val hosts = ArrayList<String>()
        var last = "unavailable"
        provider.confirm(reads.blockCall(block)) { host, answer ->
            hosts += host
            val result = answer.getOrElse {
                last = failureReason(it)
                return@confirm null
            }
            when (result) {
                is RpcResult.Err -> last = "RPC ${result.code}"
                is RpcResult.Ok -> {
                    if (result.value.isNull) {
                        last = "null"
                    } else {
                        val hash = runCatching { result.value["hash"].stringOrNull }.getOrNull()
                        if (hash != null) return@confirm CanonicalRead(hash, hosts.joinToString(" → "), "ok", null)
                        last = "no hash"
                    }
                }
            }
            null
        }?.let { return it }
        return CanonicalRead(null, hosts.joinToString(" → ").ifEmpty { "none" }, last, last)
    }

    suspend fun run(wallets: List<SyncWallet>, mode: String, head: Long?) {
        if (wallets.isEmpty()) return
        val read = readFinalized()
        if (read.height == null) {
            wallets.forEach { w ->
                val count = repoFor(w.id).confirmed(chain).size
                record(w, mode, read.outcome, "not attempted", read.endpoints, count, 0, count, head)
            }
            throw RpcException.Finality("finalized block unavailable", read.reason ?: "unavailable")
        }
        for (w in wallets) reconcile(w, mode, read.height, read.outcome, read.endpoints, head)
    }

    suspend fun recordIdle(w: SyncWallet, mode: String, head: Long?) =
        record(w, mode, "not needed", "not needed", "none", 0, 0, 0, head)

    private suspend fun reconcile(w: SyncWallet, mode: String, finalized: Long, finalizedOutcome: String, finalizedEndpoints: String, head: Long?) {
        val repo = repoFor(w.id)
        val confirmed = repo.confirmed(chain)
        val due = confirmed.filter { (it.block ?: Long.MAX_VALUE) <= finalized }
        var promoted = 0
        var canonical = "not needed"
        var endpoint = finalizedEndpoints
        for ((index, tx) in due.withIndex()) {
            val block = tx.block ?: continue
            val read = readCanonical(block)
            endpoint = listOf(finalizedEndpoints, read.endpoints).filter { it.isNotBlank() }.joinToString("; ")
            if (index == 0) canonical = read.outcome
            val hash = read.hash
            if (hash == null) {
                record(w, mode, finalizedOutcome, read.outcome, endpoint, confirmed.size, promoted, repo.confirmed(chain).size, head)
                throw RpcException.Finality("block hash unavailable", read.reason ?: "unavailable")
            }
            if (tx.blockHash == null || hash.equals(tx.blockHash, ignoreCase = true)) {
                if (repo.finalize(tx, clock.nowMs())) promoted++
            } else {
                if (index == 0) canonical = "mismatch"
                repo.revertFrom(chain, block, clock.nowMs())
                onReorg(w.id)
                break
            }
        }
        record(w, mode, finalizedOutcome, canonical, endpoint, confirmed.size, promoted, repo.confirmed(chain).size, head)
    }

    private suspend fun record(w: SyncWallet, mode: String, finalized: String, canonical: String, endpoint: String, examined: Int, promoted: Int, pending: Int, head: Long?) {
        val finalizedText = if (finalized.startsWith("finalized ")) finalized else "finalized $finalized"
        val canonicalText = if (canonical.startsWith("canonical ")) canonical else "canonical $canonical"
        runCatching {
            repoFor(w.id).putMeta(
                if (chain == app.flickwallet.core.ChainKind.BNB) "bnb_$META_FINALITY" else META_FINALITY,
                FinalityEvidence.encode(clock.nowMs(), w.label, w.accountIndex, mode, endpoint, finalizedText, canonicalText, examined, promoted, pending, head),
            )
        }
    }

    companion object {
        const val META_FINALITY = "last_finality_check"

        const val FINALITY_EVERY = 32L

        fun failureReason(t: Throwable): String = when (t) {
            is RpcException.Rpc -> "RPC ${t.code}"
            is RpcException.Http -> "HTTP ${t.status}"
            is RpcException.RateLimited -> "HTTP 429"
            is RpcException.Timeout -> "timeout"
            is RpcException.Network -> "offline"
            is RpcException.Malformed -> "bad response"
            else -> "unavailable"
        }
    }
}
