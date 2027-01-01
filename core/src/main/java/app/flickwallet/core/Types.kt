package app.flickwallet.core

import java.math.BigInteger

enum class ChainKind {
    ETH, BTC, TRON, SOLANA, BNB;

    companion object {
        const val BNB_NAME = "BNB Chain"
    }
}

object NetworkOrder {
    val DISPLAY: List<ChainKind> = listOf(ChainKind.BTC, ChainKind.ETH, ChainKind.TRON, ChainKind.SOLANA, ChainKind.BNB)

    fun supported(network: Network): List<ChainKind> = if (network == Network.MAINNET) DISPLAY else DISPLAY - ChainKind.BNB

    fun rank(chain: ChainKind): Int = DISPLAY.indexOf(chain).also { check(it >= 0) { "No display place for $chain" } }

    val COMPARATOR: Comparator<ChainKind> = compareBy { rank(it) }

    fun of(chains: Iterable<ChainKind>): List<ChainKind> { val set = chains.toSet(); return DISPLAY.filter { it in set } }

    fun <T> sort(items: Iterable<T>, chainOf: (T) -> ChainKind): List<T> = items.sortedBy { rank(chainOf(it)) }
}

enum class Network {
    MAINNET,

    TESTNET,
}

data class Account(val index: Int, val address: String, val path: String)

data class ChainKey(val index: Int, val chain: ChainKind, val pub: String?, val address: String)

sealed interface AddressCheck {
    data class Valid(val normalized: String) : AddressCheck

    data object BadChecksum : AddressCheck

    data class Invalid(val reason: String) : AddressCheck
}

data class SendRequest(
    val chainId: Long,
    val nonce: Long,
    val maxFeePerGas: BigInteger,
    val maxPriorityFeePerGas: BigInteger,
    val gasLimit: Long,
    val from: String,
    val to: String,
    val amount: BigInteger,
    val token: String? = null,
)

data class FeeLimits(val maxGasLimit: Long, val maxPriorityFeePerGas: BigInteger, val maxFeePerGas: BigInteger)

class SignedTx(val hash: String, val raw: ByteArray) {
    override fun equals(other: Any?) = other is SignedTx && hash == other.hash && raw.contentEquals(other.raw)
    override fun hashCode() = hash.hashCode()
    override fun toString() = "SignedTx($hash)"
}

sealed interface CorePlan {
    val chain: ChainKind

    data class Solana(
        val from: String, val to: String, val amount: Long, val mint: String?,
        val create: Boolean, val blockhash: String, val units: Int, val price: Long,
    ) : CorePlan {
        override val chain get() = ChainKind.SOLANA
    }

    data class Bnb(val request: SendRequest) : CorePlan {
        override val chain get() = ChainKind.BNB
    }

    data class Eth(val request: SendRequest) : CorePlan {
        override val chain get() = ChainKind.ETH
    }

    data class Btc(
        val accountXpub: String,
        val inputs: List<BtcUtxo>,
        val to: String,
        val amountSat: Long,
        val feeSat: Long,
        val changeSat: Long,
        val changeIndex: Int,
    ) : CorePlan {
        override val chain get() = ChainKind.BTC
    }

    data class Tron(
        val from: String,
        val to: String,
        val amount: Long,
        val token: String?,
        val feeLimitSun: Long,
        val refBlockNum: Long,
        val refBlockId: String,
        val timestampMs: Long,
        val expirationMs: Long,
    ) : CorePlan {
        override val chain get() = ChainKind.TRON
    }
}

data class TronLimits(val maxFeeLimitSun: Long, val maxValidityMs: Long)

class Signed(val id: String, val raw: ByteArray) {
    override fun equals(other: Any?) = other is Signed && id == other.id && raw.contentEquals(other.raw)
    override fun hashCode() = id.hashCode()
    override fun toString() = "Signed($id)"
}

sealed class CoreFailure(message: String) : Exception(message) {
    class UnknownWord(val position: Int) : CoreFailure("word ${position + 1} is not in the word list")
    class BadChecksum : CoreFailure("phrase checksum does not match")
    class WrongWordCount(val count: Int) : CoreFailure("phrase has $count words, expected 12 or 24")
    class InvalidEntropy(val length: Int) : CoreFailure("entropy has $length bytes")
    class InvalidAddress : CoreFailure("invalid address")
    class BadAddressChecksum : CoreFailure("address checksum does not match")
    class WrongChainId(val chainId: Long) : CoreFailure("chain id $chainId does not match the network")
    class RecipientIsToken : CoreFailure("the recipient is a token contract")
    class ZeroAddress : CoreFailure("the zero address")
    class FeeTooHigh : CoreFailure("fee too high")

    class SignedTxMismatch(val field: String) : CoreFailure("signed transaction does not match the request: $field")

    class UnknownToken : CoreFailure("unknown token contract")
    class Encoding(detail: String) : CoreFailure(detail)
    class InsufficientFunds : CoreFailure("not enough funds for the amount and the fee")

    class AmountTooSmall : CoreFailure("amount below the dust limit")
    class Random : CoreFailure("random source failed")

    class WrongKey : CoreFailure("the key does not open this vault")

    class BadVault : CoreFailure("vault file not readable")
    class Internal : CoreFailure("internal error")
}

class QrCode(val size: Int, val modules: ByteArray)

data class BtcUtxo(val txid: String, val vout: Int, val valueSat: Long, val change: Int, val index: Int)

data class BtcSendRequest(
    val accountXpub: String,
    val utxos: List<BtcUtxo>,
    val to: String,
    val amountSat: Long?,
    val feeRateSatVb: Long,
    val changeIndex: Int,
)

data class BtcPlan(val amountSat: Long, val feeSat: Long, val changeSat: Long, val vbytes: Long, val coins: List<BtcUtxo>) {
    val inputs: Int get() = coins.size
}

class BtcSigned(val txid: String, val raw: ByteArray, val plan: BtcPlan) {
    override fun equals(other: Any?) = other is BtcSigned && txid == other.txid && raw.contentEquals(other.raw)
    override fun hashCode() = txid.hashCode()
    override fun toString() = "BtcSigned($txid)"
}
