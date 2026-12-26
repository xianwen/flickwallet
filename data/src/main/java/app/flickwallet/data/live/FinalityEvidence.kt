package app.flickwallet.data.live


import app.flickwallet.data.format.HomeFormat
object FinalityEvidence {
    fun encode(
        atMs: Long, wallet: String, accountIndex: Int, mode: String, endpoint: String,
        finalized: String, canonical: String, examined: Int, promoted: Int, pending: Int, head: Long?,
    ): String = "At: ${HomeFormat.dateTime(atMs)}\nWallet: ${safe(wallet, 24)}, account ${accountIndex + 1}\nMode: ${safe(mode, 16)}\nEndpoint: ${safe(endpoint, 96)}\nFinalized: ${safe(finalized, 96)}\nCanonical: ${safe(canonical, 96)}\nRows: $examined checked, $promoted final, $pending pending\nHead: ${head ?: "unknown"}"

    fun safe(value: String, max: Int): String = value.take(max).replace('\n', ' ').replace('\r', ' ').replace('\t', ' ')
}
