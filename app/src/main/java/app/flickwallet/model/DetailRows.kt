package app.flickwallet.model

import app.flickwallet.core.ChainKind
import app.flickwallet.core.Network
import app.flickwallet.data.store.TxStatus

object DetailRows {
    data class Row(val label: String, val value: String)

    const val NETWORK = "Network"
    const val DATE = "Date"
    const val CONFIRMATIONS = "Confirmations"

    fun network(chain: ChainKind, network: Network): String = when (chain) {
        ChainKind.ETH -> if (network == Network.MAINNET) "Ethereum" else "Ethereum Sepolia testnet"
        ChainKind.BTC -> if (network == Network.MAINNET) "Bitcoin" else "Bitcoin testnet"
        ChainKind.SOLANA -> if (network == Network.MAINNET) "Solana" else "Solana devnet"
        ChainKind.TRON -> if (network == Network.MAINNET) "Tron" else "Tron Nile testnet"
    }

    fun confirmations(status: TxStatus, block: Long?, head: Long?): Long? =
        if (status != TxStatus.CONFIRMED || block == null || head == null || head < block) null else head - block + 1

    fun spedUp(spedUpAtMs: Long?, status: TxStatus, time: (Long) -> String): Row? =
        spedUpAtMs?.takeIf { status.inFlight }?.let { Row(SpeedUpText.SPED_UP_LABEL, time(it)) }

    fun rows(network: String, date: String?, spedUp: List<Row> = emptyList(), confirmations: Long?): List<Row> =
        listOfNotNull(Row(NETWORK, network), date?.let { Row(DATE, it) }) + spedUp +
            listOfNotNull(confirmations?.let { Row(CONFIRMATIONS, "%,d".format(it)) })
}
