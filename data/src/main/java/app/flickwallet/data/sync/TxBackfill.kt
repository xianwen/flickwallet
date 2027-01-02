package app.flickwallet.data.sync

import app.flickwallet.core.AddressCheck
import app.flickwallet.core.FlickCore
import app.flickwallet.data.eth.EthParse
import app.flickwallet.data.eth.EvmSendReads
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.model.Hex
import app.flickwallet.data.rpc.RpcResult
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.WalletRepository

import app.flickwallet.data.rpc.RpcCall
class TxBackfill(
    private val reads: EvmSendReads,
    private val repo: WalletRepository,
    private val account: String,
    private val lane: RpcLane,
) {
    suspend fun backfillFees(hashes: Set<String>? = null, max: Int = 10) {
        val rows = repo.feeMissing(500, reads.net.native.chain).filter { (hashes == null || it.hash in hashes) && TX_HASH.matches(it.hash) && it.hash !in feeTried }
            .distinctBy { it.hash }.take(max)
        if (rows.isEmpty()) return
        feeTried += rows.map { it.hash }
        val r = runCatching { lane.batch(rows.map { reads.receiptCall(it.hash) }) }.getOrNull() ?: return
        rows.forEachIndexed { i, row ->
            val v = r[i].okValue()?.takeIf { !it.isNull } ?: return@forEachIndexed
            val sender = signerOf(v, row.hash) ?: return@forEachIndexed
            corroboratedSigner(row, v, null)?.let { repo.setTxSender(row, it); senderTried += row.hash }
            if (!sender.equals(account, ignoreCase = true)) { repo.markNotSender(row.hash, reads.net.native.chain); return@forEachIndexed }
            val fee = runCatching { EthParse.receipt(v)?.fee }.getOrNull() ?: return@forEachIndexed
            repo.setFee(row.hash, fee, reads.net.native.chain)
        }
    }

    suspend fun backfillSenders(max: Int = SENDER_ROWS, passes: Int = SENDER_PASSES) {
        val handled = HashSet<String>()
        repeat(passes) { if (!senderPass(max, handled)) return }
    }

    private suspend fun senderPass(max: Int, handled: MutableSet<String>): Boolean {
        val found = repo.sendersMissing(reads.net.native.chain, max, handled + senderTried)
            .filter { it.hash !in senderTried && it.hash !in handled }
        handled += found.map { it.hash }
        val rows = found.filter { TX_HASH.matches(it.hash) }
        if (rows.isEmpty()) return found.isNotEmpty()
        val calls = ArrayList<RpcCall>()
        val receiptAt = HashMap<String, Int>()
        val txAt = HashMap<String, Int>()
        rows.forEach { row ->
            if (row.hash !in receiptAt) {
                receiptAt[row.hash] = calls.size
                calls += reads.receiptCall(row.hash)
            }
            if (row.logIndex == BLOCKSCOUT_TX_INDEX && row.hash !in txAt) {
                txAt[row.hash] = calls.size
                calls += reads.transactionCall(row.hash)
            }
        }
        val r = runCatching { lane.batch(calls) }.getOrNull()
        if (r == null) {
            rows.forEach { noAnswer(it.hash) }
            return false
        }
        val borne = HashSet<String>()
        rows.forEach { row ->
            val sender = corroboratedSigner(row, r[receiptAt.getValue(row.hash)].okValue(), txAt[row.hash]?.let { r[it].okValue() })
            if (sender == null) return@forEach
            borne += row.hash
            repo.setTxSender(row, sender)
            if (!sender.equals(account, ignoreCase = true)) repo.markNotSender(row.hash, reads.net.native.chain)
        }
        rows.map { it.hash }.distinct().forEach { hash ->
            if (hash in borne) senderTried += hash else noAnswer(hash)
        }
        return true
    }

    private fun corroboratedSigner(row: TxRow, receipt: JsonValue?, tx: JsonValue?): String? {
        val signer = signerOf(receipt, row.hash) ?: return null
        if (!signer.equals(account, ignoreCase = true)) return signer
        return if (bornOut(row, receipt!!, tx)) signer else null
    }

    private fun signerOf(receipt: JsonValue?, hash: String): String? {
        if (receipt == null || receipt.isNull) return null
        if (!receipt["transactionHash"].stringOrNull.equals(hash, ignoreCase = true)) return null
        val parsed = runCatching { EthParse.receipt(receipt) }.getOrNull() ?: return null
        if (!parsed.success) return null
        val raw = receipt["from"].stringOrNull ?: return null
        return (FlickCore.validateAddress(reads.net.network, raw) as? AddressCheck.Valid)?.normalized
    }

    private fun bornOut(row: TxRow, receipt: JsonValue, tx: JsonValue?): Boolean {
        val to = row.counterparty ?: return false
        return when {
            row.logIndex >= 0 -> {
                val token = reads.net.tokenContract(row.asset) ?: return false
                (receipt["logs"] as? JsonValue.Arr)?.items.orEmpty().any { log ->
                    val ev = runCatching { EthParse.transfer(log) }.getOrNull() ?: return@any false
                    ev.token.equals(token, true) && ev.from.equals(account, true) &&
                        ev.to.equals(to, true) && ev.amount == row.amount && ev.logIndex == row.logIndex
                }
            }
            row.logIndex == BLOCKSCOUT_TX_INDEX -> {
                if (tx == null || tx.isNull) return false
                if (!tx["hash"].stringOrNull.equals(row.hash, ignoreCase = true)) return false
                if (tx["from"].stringOrNull?.equals(account, ignoreCase = true) != true) return false
                if (tx["to"].stringOrNull?.equals(to, ignoreCase = true) != true) return false
                runCatching { Hex.quantity(tx["value"].string) }.getOrNull() == row.amount
            }
            else -> false
        }
    }

    private fun noAnswer(hash: String) {
        val n = senderAttempts.merge(hash, 1, Int::plus) ?: 1
        if (n >= SENDER_ATTEMPTS) senderTried += hash
    }

    private val feeTried = java.util.Collections.synchronizedSet(HashSet<String>())
    private val senderTried: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val senderAttempts = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun forgetSenders() {
        senderTried.clear()
        senderAttempts.clear()
    }

    private fun RpcResult.okValue(): JsonValue? = (this as? RpcResult.Ok)?.value

    companion object {
        private val TX_HASH = Regex("^0x[0-9a-fA-F]{64}$")

        const val SENDER_ATTEMPTS = 3

        const val SENDER_PASSES = 5

        const val SENDER_ROWS = 5

        const val BLOCKSCOUT_TX_INDEX = -2L
    }
}
