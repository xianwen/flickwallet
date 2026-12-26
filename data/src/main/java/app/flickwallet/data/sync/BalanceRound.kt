package app.flickwallet.data.sync

import java.math.BigInteger
import app.flickwallet.data.eth.Abi
import app.flickwallet.data.eth.EthReads
import app.flickwallet.data.eth.Multicall3
import app.flickwallet.data.eth.Result3
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.Hex
import app.flickwallet.data.rpc.RpcResult

internal object BalanceRound {
    fun decode(reads: EthReads, wallets: List<SyncWallet>, round: Round, results: List<RpcResult>,
        withBlockNumber: Boolean, knownBlock: Long? = null,
    ): BatchVerification<AssetId>? {
        val samples = samples(reads, wallets, round, results, withBlockNumber)
        if (samples.isEmpty()) return null
        return BatchVerification.batch(AssetId.ETH, reads.net.tokens, samples, knownBlock)
    }

    fun samples(reads: EthReads, wallets: List<SyncWallet>, round: Round, results: List<RpcResult>,
        withBlockNumber: Boolean,
    ): Map<Long, BatchVerification.Sample<AssetId>> {
        val samples = LinkedHashMap<Long, BatchVerification.Sample<AssetId>>()
        val tokens = reads.net.tokens
        val per = 1 + tokens.size
        for (p in round.parts(Part.Kind.BALANCES)) {
            val group = wallets.filter { it.id in p.walletIds }
            val ok = p.of(results).single() as? RpcResult.Ok ?: continue
            val r = runCatching { Multicall3.decode(Hex.decode(ok.value.string)) }.getOrNull() ?: continue
            if (r.size != group.size * per + 1 + if (withBlockNumber) 1 else 0) continue
            val height = if (withBlockNumber) r.last().uintOrNull()?.takeIf { it.bitLength() <= 63 }?.toLong() else null
            group.forEachIndexed { index, w ->
                val amounts = linkedMapOf(AssetId.ETH to r[index * per].uintOrNull())
                tokens.forEachIndexed { t, asset -> amounts[asset] = r[index * per + t + 1].uintOrNull() }
                val failed = round.parts.filter { w.id in it.walletIds && it.of(results).any { reply -> reply !is RpcResult.Ok } }
                samples[w.id] = BatchVerification.Sample(amounts, height, failed.size, failed.count { it.kind == Part.Kind.LOGS })
            }
        }
        return samples
    }

    private fun Result3.uintOrNull(): BigInteger? = if (success && returnData.size == 32) Abi.uint(returnData, 0) else null
}
