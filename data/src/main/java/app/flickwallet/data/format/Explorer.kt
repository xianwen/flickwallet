package app.flickwallet.data.format

import app.flickwallet.core.ChainKind
import app.flickwallet.core.Network
import app.flickwallet.data.store.TxStatus

object Explorer {
    fun host(network: Network): String = if (network == Network.MAINNET) "etherscan.io" else "sepolia.etherscan.io"

    fun label(network: Network): String = if (network == Network.MAINNET) "View on Etherscan" else "View on Sepolia Etherscan"

    fun buttonLabel(network: Network): String = "${label(network)}, opens your browser"

    const val LINK_COPIED = "Link copied"
    const val CLIP_LABEL = "Etherscan link"

    fun isTxHash(hash: String?): Boolean =
        hash != null && hash.length == 66 && hash.startsWith("0x") &&
            hash.drop(2).all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    fun txUrl(network: Network, hash: String): String? =
        if (isTxHash(hash)) "https://${host(network)}/tx/$hash" else null

    fun shows(status: TxStatus, hash: String): Boolean = isTxHash(hash) && when (status) {
        TxStatus.PENDING, TxStatus.CONFIRMED, TxStatus.FINAL, TxStatus.FAILED -> true
        TxStatus.SIGNED, TxStatus.UNSEEN, TxStatus.REJECTED, TxStatus.REPLACED, TxStatus.SUPERSEDED, TxStatus.DROPPED, TxStatus.EXPIRED -> false
    }
}

object BtcExplorer {
    const val BUTTON_LABEL = "View on mempool.space, opens your browser"
    const val CLIP_LABEL = "mempool.space link"

    fun isTxid(txid: String?): Boolean = txid != null && txid.length == 64 && txid.all { it in '0'..'9' || it in 'a'..'f' }

    fun txUrl(network: Network, txid: String): String? =
        if (isTxid(txid)) (if (network == Network.MAINNET) "https://mempool.space/tx/" else "https://mempool.space/testnet4/tx/") + txid else null

    fun shows(status: TxStatus, txid: String): Boolean = isTxid(txid) && (status == TxStatus.PENDING || status == TxStatus.CONFIRMED || status == TxStatus.FINAL)
}

object TronExplorer {
    fun buttonLabel(network: Network): String = if (network == Network.MAINNET) "View on Tronscan, opens your browser" else "View on Nile Tronscan, opens your browser"
    const val CLIP_LABEL = "Tronscan link"

    fun isTxid(txid: String?): Boolean = txid != null && txid.length == 64 && txid.all { it in '0'..'9' || it in 'a'..'f' }

    fun txUrl(network: Network, txid: String): String? =
        if (isTxid(txid)) (if (network == Network.MAINNET) "https://tronscan.org/#/transaction/" else "https://nile.tronscan.org/#/transaction/") + txid else null

    fun shows(status: TxStatus, txid: String): Boolean = isTxid(txid) && when (status) {
        TxStatus.PENDING, TxStatus.CONFIRMED, TxStatus.FINAL, TxStatus.FAILED -> true
        TxStatus.SIGNED, TxStatus.UNSEEN, TxStatus.REJECTED, TxStatus.REPLACED, TxStatus.SUPERSEDED, TxStatus.DROPPED, TxStatus.EXPIRED -> false
    }
}

class ChainExplorer(
    val txUrl: (Network, String) -> String?,
    val shows: (TxStatus, String) -> Boolean,
    val buttonLabel: (Network) -> String,
    val clipLabel: String,
    val site: (Network) -> String,
)

object Explorers {
    private val eth = ChainExplorer(Explorer::txUrl, Explorer::shows, Explorer::buttonLabel, Explorer.CLIP_LABEL) { n -> if (n == Network.MAINNET) "Etherscan" else "Sepolia Etherscan" }
    private val btc = ChainExplorer(BtcExplorer::txUrl, BtcExplorer::shows, { BtcExplorer.BUTTON_LABEL }, BtcExplorer.CLIP_LABEL) { "mempool.space" }
    private val signature = Regex("[1-9A-HJ-NP-Za-km-z]{64,88}")
    private val solana = ChainExplorer(
        { n, id -> if (signature.matches(id)) "https://explorer.solana.com/tx/$id" + if (n == Network.TESTNET) "?cluster=devnet" else "" else null },
        { status, id -> signature.matches(id) && status in listOf(TxStatus.PENDING, TxStatus.CONFIRMED, TxStatus.FINAL, TxStatus.FAILED) },
        { "View on Solana Explorer, opens your browser" }, "Solana Explorer link",
        { "Solana Explorer" },
    )
    private val tron = ChainExplorer(TronExplorer::txUrl, TronExplorer::shows, TronExplorer::buttonLabel, TronExplorer.CLIP_LABEL) { n -> if (n == Network.MAINNET) "Tronscan" else "Nile Tronscan" }

    fun of(chain: ChainKind): ChainExplorer = when (chain) {
        ChainKind.BNB -> ChainExplorer(
            { n, id -> if (n == Network.MAINNET && Explorer.isTxHash(id)) "https://bscscan.com/tx/$id" else null },
            Explorer::shows, { "BscScan" }, "BscScan", { "BscScan" },
        )
        ChainKind.ETH -> eth
        ChainKind.BTC -> btc
        ChainKind.SOLANA -> solana
        ChainKind.TRON -> tron
    }
}
