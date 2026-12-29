package app.flickwallet.data.format

import app.flickwallet.data.send.SendRefusal

object RejectText {
    fun kind(message: String?): SendRefusal.Rejected {
        val m = message?.lowercase() ?: return SendRefusal.Rejected.OTHER
        return when {
            "base fee" in m || "fee too low" in m || "underpriced" in m -> SendRefusal.Rejected.FEE
            "nonce too low" in m -> SendRefusal.Rejected.NONCE
            "insufficient funds" in m -> SendRefusal.Rejected.FUNDS
            else -> SendRefusal.Rejected.OTHER
        }
    }
}
