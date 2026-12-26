package app.flickwallet.data.format

object RejectText {
    private enum class Kind { FEE, NONCE, FUNDS, OTHER }

    private fun kind(message: String?): Kind {
        val m = message?.lowercase() ?: return Kind.OTHER
        return when {
            "base fee" in m || "fee too low" in m || "underpriced" in m -> Kind.FEE
            "nonce too low" in m -> Kind.NONCE
            "insufficient funds" in m -> Kind.FUNDS
            else -> Kind.OTHER
        }
    }

    fun reasonAndNextStep(message: String?): String = when (kind(message)) {
        Kind.FEE -> "The fee was below what Ethereum needs right now. Go back to review to send with the new fee."
        Kind.NONCE -> "Another transaction already used this number. Go back to review to send again."
        Kind.FUNDS -> "There isn't enough ETH for the amount and the fee. Go back and lower the amount."
        Kind.OTHER -> "Ethereum refused this send. Go back to review to try again."
    }

    fun shortReason(message: String?): String = when (kind(message)) {
        Kind.FEE -> "the fee was too low"
        Kind.NONCE -> "another transaction used the same number"
        Kind.FUNDS -> "not enough ETH for the amount and the fee"
        Kind.OTHER -> "Ethereum refused it"
    }
}
