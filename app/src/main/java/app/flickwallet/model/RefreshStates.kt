package app.flickwallet.model


import app.flickwallet.core.ChainKind
object RefreshStates {
    const val REFRESH = "Refresh"
    const val REFRESHING = "Refreshing"

    data class End(val walletId: Long, val ok: Boolean, val seq: Long, val chains: Map<ChainKind, Boolean> = emptyMap()) {
        val failedChains: Set<ChainKind> get() = chains.filterValues { !it }.keys
    }

    fun announcement(chipSpoken: String?, balance: String? = null): String =
        chipSpoken ?: ("Refreshed" + (balance?.let { ". Balance $it" } ?: ""))
}
