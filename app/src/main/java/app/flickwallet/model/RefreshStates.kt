package app.flickwallet.model

import app.flickwallet.R
import app.flickwallet.core.ChainKind
object RefreshStates {
    val REFRESH: String get() = AppText(R.string.chip_refresh)
    val REFRESHING: String get() = AppText(R.string.chip_refreshing)

    data class End(val walletId: Long, val ok: Boolean, val seq: Long, val chains: Map<ChainKind, Boolean> = emptyMap()) {
        val failedChains: Set<ChainKind> get() = chains.filterValues { !it }.keys
    }

    fun announcement(chipSpoken: String?, balance: String? = null): String =
        chipSpoken ?: (balance?.let { AppText(R.string.refresh_done_balance, it) } ?: AppText(R.string.chip_refreshed))
}
