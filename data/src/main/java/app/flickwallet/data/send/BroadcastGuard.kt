package app.flickwallet.data.send

import app.flickwallet.core.CoreFailure
import app.flickwallet.core.CorePlan
import app.flickwallet.core.SendRequest
import app.flickwallet.core.SignedTx
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxRow

object BroadcastGuard {
    const val MISMATCH_ERROR = "Nothing was sent. The signed transaction did not match what you reviewed."

    internal fun check(net: EthNetwork, from: String, row: TxRow): CheckedTx {
        if (row.direction != Direction.OUT || row.logIndex != -1L) throw CoreFailure.SignedTxMismatch("row")
        val raw = row.raw ?: throw CoreFailure.SignedTxMismatch("raw")
        val token = if (row.asset == AssetId.ETH) null else net.tokenContract(row.asset) ?: throw CoreFailure.UnknownToken()
        val request = SendRequest(
            chainId = net.chainId,
            nonce = row.nonce ?: throw CoreFailure.SignedTxMismatch("nonce"),
            maxFeePerGas = row.maxFee ?: throw CoreFailure.SignedTxMismatch("max_fee"),
            maxPriorityFeePerGas = row.maxPriority ?: throw CoreFailure.SignedTxMismatch("max_priority"),
            gasLimit = row.gasLimit ?: throw CoreFailure.SignedTxMismatch("gas_limit"),
            from = from,
            to = row.counterparty ?: throw CoreFailure.SignedTxMismatch("to"),
            amount = row.amount,
            token = token,
        )
        return CheckedTx.verified(net.network, CorePlan.Eth(request), row.hash, raw)
    }

    internal fun check(net: EthNetwork, from: String, row: TxRow, signed: SignedTx): CheckedTx {
        if (signed.hash != row.hash) throw CoreFailure.SignedTxMismatch("hash")
        if (!signed.raw.contentEquals(row.raw ?: throw CoreFailure.SignedTxMismatch("raw"))) throw CoreFailure.SignedTxMismatch("raw")
        return check(net, from, row)
    }
}
