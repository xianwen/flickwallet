package app.flickwallet.data.store

import java.math.BigInteger
import app.flickwallet.data.model.AssetId

import app.flickwallet.data.format.SpamRules
enum class TxStatus {
    SIGNED,
    PENDING,

    UNSEEN,
    CONFIRMED,
    FINAL,
    REJECTED,

    FAILED,

    SUPERSEDED,

    REPLACED,

    DROPPED,

    EXPIRED,
    ;

    val inFlight: Boolean get() = this == SIGNED || this == PENDING || this == UNSEEN
}

enum class Direction { OUT, IN }

internal inline fun <reified E : Enum<E>> storedEnum(name: String?): E? = enumValues<E>().firstOrNull { it.name == name }

data class TxRow(
    val id: Long = 0,
    val hash: String,
    val logIndex: Long = -1,
    val direction: Direction,
    val asset: AssetId,
    val counterparty: String?,
    val amount: BigInteger,
    val status: TxStatus,
    val nonce: Long? = null,
    val raw: ByteArray? = null,
    val maxFee: BigInteger? = null,
    val maxPriority: BigInteger? = null,
    val gasLimit: Long? = null,
    val block: Long? = null,
    val blockHash: String? = null,
    val fee: BigInteger? = null,
    val error: String? = null,
    val replacedBy: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val blockTime: Long? = null,
    val pendingFeeEstimate: BigInteger? = null,
    val unknownChecks: Int = 0,
    val unknownMs: Long = 0,
    val unknownAt: Long? = null,
    val stagedBelow: Long? = null,
    val txSender: String? = null,
) {
    val at: Long get() = blockTime ?: createdAt

    val signedHere: Boolean get() = logIndex == -1L && raw != null

    val knownAt: Long? get() = shownAt()

    fun shownAt(firstSignedMs: Long? = null): Long? = blockTime ?: if (signedHere) firstSignedMs ?: createdAt else null

    val shown: Boolean get() = knownAt != null || status.inFlight

    companion object {
        const val SHOWN_SQL = "(block_time IS NOT NULL OR (log_index = -1 AND raw IS NOT NULL) OR status IN ('SIGNED','PENDING','UNSEEN'))"

        const val OWN_PAIR = "own speed-up pair"

        const val NOT_SENDER = "sent by another address"
    }
}

data class BalanceRow(val asset: AssetId, val units: BigInteger, val block: Long?, val readAt: Long)

data class PriceRow(val answer: BigInteger, val decimals: Int, val updatedAtSec: Long, val readAt: Long)

data class HistoryProgress(
    val source: String,
    val stream: String,
    val newestBlock: Long? = null,
    val nextPage: String? = null,
    val done: Boolean = false,
    val oldestTime: Long? = null,
    val fetched: Long = 0,
    val topBlock: Long? = null,
    val lowBlock: Long? = null,
)

data class Counterparty(val address: String, val sentTo: Boolean, val lastAt: Long)

data class HiddenTx(val row: TxRow, val reason: SpamRules.Hidden)

data class ActivityRows(val rows: List<TxRow> = emptyList(), val peers: List<TxRow> = emptyList(), val hidden: List<HiddenTx> = emptyList()) {
    val withPeers: List<TxRow> by lazy {
        if (peers.isEmpty()) rows else rows.mapTo(HashSet()) { it.id }.let { ids -> rows + peers.filter { it.id !in ids } }
    }
}
