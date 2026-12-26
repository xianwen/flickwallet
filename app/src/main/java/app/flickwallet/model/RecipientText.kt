package app.flickwallet.model

import app.flickwallet.core.AddressCheck

import app.flickwallet.core.ChainKind
object RecipientText {
    const val TRIMMED = "Removed spaces from the start or end."

    const val ETH_TYPO = "This address has a typo: its capital letters don't match. Copy it again."

    const val TRON_TYPO = "This address has a typo. Check it."

    fun of(chain: ChainKind, text: String, check: AddressCheck?): String? = when (chain) {
        ChainKind.ETH -> error(text, check)
        ChainKind.BTC -> btc(check)
        ChainKind.SOLANA -> when {
            check == null || check is AddressCheck.Valid -> null
            text.trim().startsWith("0x", ignoreCase = true) -> "This is an Ethereum address. Paste a Solana address."
            else -> "This is not a Solana address."
        }
        ChainKind.TRON -> tron(text, check)
    }

    private fun btc(check: AddressCheck?): String? = when ((check as? AddressCheck.Invalid)?.reason) {
        null -> null
        "ethereum address" -> "This is an Ethereum address. Pick ETH, USDT or USDC, or paste a Bitcoin address."
        else -> "This is not a Bitcoin address. Paste one that starts with bc1, 1 or 3."
    }

    private fun tron(text: String, check: AddressCheck?): String? = when (check) {
        null, is AddressCheck.Valid -> null
        is AddressCheck.BadChecksum -> TRON_TYPO
        is AddressCheck.Invalid -> when {
            text.trim().startsWith("0x") -> "This is an Ethereum address. Paste a Tron address, T…"
            text.trim().lowercase().let { it.startsWith("bc1") || it.startsWith("tb1") } -> "This is a Bitcoin address. Paste a Tron address, T…"
            else -> "This is not a Tron address. Paste one that starts with T."
        }
    }

    fun error(text: String, check: AddressCheck?): String? = when (check) {
        null, is AddressCheck.Valid -> null
        AddressCheck.BadChecksum -> ETH_TYPO
        is AddressCheck.Invalid -> invalid(text, check.reason)
    }

    private fun invalid(text: String, reason: String): String {
        val t = text.trim()
        val hex = t.removePrefix("0x")
        return when {
            t.any { it.isWhitespace() } -> "This address has a space in it. An Ethereum address has none."
            t.any { it.code !in 0x21..0x7e } -> "This address has hidden or unusual characters. Copy it again from where you got it."
            !t.startsWith("0x") -> "This is not an Ethereum address. Paste one that starts with 0x."
            hex.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' } -> "This address has a character that is not 0 to 9 or a to f."
            hex.length != 40 -> "This address has ${hex.length} characters after 0x. An Ethereum address has 40."
            hex.all { it == '0' } -> "This is the zero address. Anything sent to it is lost."
            reason == "invalid address" -> "This is not a usable Ethereum address."
            else -> "This is not an Ethereum address: $reason."
        }
    }
}
