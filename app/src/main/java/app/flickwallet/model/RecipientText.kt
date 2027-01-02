package app.flickwallet.model

import app.flickwallet.core.AddressCheck

import app.flickwallet.core.ChainKind
import app.flickwallet.R
object RecipientText {
    val TRIMMED: String get() = AppText(R.string.recipient_trimmed)

    val ETH_TYPO: String get() = AppText(R.string.recipient_eth_typo)

    val TRON_TYPO: String get() = AppText(R.string.recipient_tron_typo)

    fun of(chain: ChainKind, text: String, check: AddressCheck?): String? = when (chain) {
        ChainKind.ETH, ChainKind.BNB -> error(text, check, chain)
        ChainKind.BTC -> btc(check)
        ChainKind.SOLANA -> when {
            check == null || check is AddressCheck.Valid -> null
            text.trim().startsWith("0x", ignoreCase = true) -> AppText(R.string.recipient_sol_is_eth)
            else -> AppText(R.string.recipient_sol_not)
        }
        ChainKind.TRON -> tron(text, check)
    }

    private fun btc(check: AddressCheck?): String? = when ((check as? AddressCheck.Invalid)?.reason) {
        null -> null
        "ethereum address" -> AppText(R.string.recipient_btc_is_eth)
        else -> AppText(R.string.recipient_btc_not)
    }

    private fun tron(text: String, check: AddressCheck?): String? = when (check) {
        null, is AddressCheck.Valid -> null
        is AddressCheck.BadChecksum -> TRON_TYPO
        is AddressCheck.Invalid -> when {
            text.trim().startsWith("0x") -> AppText(R.string.recipient_tron_is_eth)
            text.trim().lowercase().let { it.startsWith("bc1") || it.startsWith("tb1") } -> AppText(R.string.recipient_tron_is_btc)
            else -> AppText(R.string.recipient_tron_not)
        }
    }

    fun error(text: String, check: AddressCheck?, chain: ChainKind = ChainKind.ETH): String? = when (check) {
        null, is AddressCheck.Valid -> null
        AddressCheck.BadChecksum -> ETH_TYPO
        is AddressCheck.Invalid -> invalid(text, check.reason, chain)
    }

    private fun invalid(text: String, reason: String, chain: ChainKind): String {
        val bnb = chain == ChainKind.BNB
        val t = text.trim()
        val hex = t.removePrefix("0x")
        return when {
            t.any { it.isWhitespace() } -> AppText(if (bnb) R.string.recipient_bnb_space else R.string.recipient_eth_space)
            t.any { it.code !in 0x21..0x7e } -> AppText(R.string.recipient_eth_hidden)
            !t.startsWith("0x") -> AppText(if (bnb) R.string.recipient_bnb_not else R.string.recipient_eth_not)
            hex.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' } -> AppText(R.string.recipient_eth_hex)
            hex.length == 1 -> AppText(if (bnb) R.string.recipient_bnb_length_one else R.string.recipient_eth_length_one)
            hex.length != 40 -> AppText(if (bnb) R.string.recipient_bnb_length else R.string.recipient_eth_length, hex.length)
            hex.all { it == '0' } -> AppText(R.string.recipient_eth_zero)
            reason == "invalid address" -> AppText(R.string.recipient_eth_unusable)
            else -> AppText(R.string.recipient_eth_reason, reason)
        }
    }
}
