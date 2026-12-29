package app.flickwallet.data.btc

import java.math.BigInteger
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus

data class BtcBalance(
    val spendableSat: Long,
    val receivingSat: Long,
)

data class BtcCoin(val txid: String, val vout: Int, val valueSat: Long, val change: Int, val index: Int, val confirmed: Boolean)

const val BTC_FINAL_CONFIRMATIONS = 3

object BtcLedger {
    const val MANY_INPUTS = "inputs:"

    fun status(height: Long?, tip: Long): TxStatus = when {
        height == null -> TxStatus.PENDING
        tip - height + 1 >= BTC_FINAL_CONFIRMATIONS -> TxStatus.FINAL
        else -> TxStatus.CONFIRMED
    }

    const val DATA_OUTPUT = "data-output"

    fun confirmations(height: Long?, tip: Long): Long = if (height == null) 0 else (tip - height + 1).coerceAtLeast(1)

    fun rows(txs: Collection<BtcTx>, own: Set<String>, tip: Long, nowMs: Long): List<TxRow> = txs.distinctBy { it.txid }.map { t ->
        val ownIn = t.inputs.filter { it.address in own }
        val out = ownIn.isNotEmpty()
        val created = t.timeSec?.times(1000) ?: nowMs
        val counterparty: String?
        val amount: Long
        if (out) {
            val foreign = t.outputs.filter { it.address !in own }
            val sent = foreign.sumOf { it.valueSat }
            amount = if (sent == 0L) t.feeSat else sent
            counterparty = foreign.firstOrNull { it.address != null }?.address
                ?: if (foreign.isEmpty()) {
                    t.outputs.firstOrNull { o -> t.inputs.none { it.address == o.address } }?.address ?: t.outputs.firstOrNull()?.address
                } else {
                    DATA_OUTPUT
                }
        } else {
            amount = t.outputs.filter { it.address in own }.sumOf { it.valueSat }
            val senders = t.inputs.mapNotNull { it.address }.distinct()
            counterparty = if (senders.size == 1) senders.single() else "$MANY_INPUTS${senders.size}"
        }
        TxRow(
            hash = t.txid,
            direction = if (out) Direction.OUT else Direction.IN,
            asset = AssetId.BTC,
            counterparty = counterparty,
            amount = BigInteger.valueOf(amount),
            status = status(t.height, tip),
            block = t.height,
            fee = if (out) BigInteger.valueOf(t.feeSat) else null,
            createdAt = created,
            updatedAt = nowMs,
            blockTime = t.timeSec?.times(1000),
        )
    }

    fun coins(utxos: Map<Pair<Int, Int>, List<BtcIndexedUtxo>>, txs: Collection<BtcTx>, own: Set<String>): List<BtcCoin> {
        val ownSpends = txs.filter { t -> t.inputs.any { it.address in own } }.map { it.txid }.toSet()
        return utxos.flatMap { (at, list) ->
            list.filter { it.height != null || it.txid in ownSpends }
                .map { BtcCoin(it.txid, it.vout, it.valueSat, at.first, at.second, it.height != null) }
        }.distinctBy { it.txid to it.vout }
    }

    fun balance(utxos: Map<Pair<Int, Int>, List<BtcIndexedUtxo>>, txs: Collection<BtcTx>, own: Set<String>, complete: Boolean = true): BtcBalance {
        val spendable = coins(utxos, txs, own).sumOf { it.valueSat }
        val ownSpends = txs.filter { t -> t.inputs.any { it.address in own } }.map { it.txid }.toSet()
        val known = if (complete) null else txs.map { it.txid }.toSet()
        val receiving = utxos.values.flatten().filter { it.height == null && it.txid !in ownSpends && (known == null || it.txid in known) }
            .distinctBy { it.txid to it.vout }.sumOf { it.valueSat }
        return BtcBalance(spendable, receiving)
    }
}
