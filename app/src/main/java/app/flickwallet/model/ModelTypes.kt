package app.flickwallet.model

import android.content.SharedPreferences
import app.flickwallet.data.format.HomeView

import app.flickwallet.data.model.AssetId
import app.flickwallet.data.price.UsdPrices
import app.flickwallet.data.store.AssetSort
enum class LockTimeout(val label: String, val ms: Long, val short: String) {
    OFF("Off", Long.MAX_VALUE, "Off"),
    IMMEDIATELY("Immediately", 0, "Immediately"),
    ONE_MINUTE("After 1 minute away", 60_000, "1 minute"),
    FIVE_MINUTES("After 5 minutes away", 300_000, "5 minutes"),
    ;

    companion object {
        fun read(p: SharedPreferences) = runCatching { valueOf(p.getString("lock", ONE_MINUTE.name)!!) }.getOrDefault(ONE_MINUTE)
    }
}

data class WalletInfo(
    val index: Int,
    val address: String,
    val id: Long = 1,
    val name: String = "Wallet 1",
    val phraseId: String? = null,
)

data class HistoryNotice(val walletId: Long, val text: String, val episode: Long)

data class SheetRow(
    val id: Long,
    val name: String,
    val shortAddress: String,
    val total: String?,
    val pending: String?,
    val active: Boolean,
    val groupId: Long? = null,
    val zero: Boolean = false,
    val sending: Boolean = false,
)

data class HomeUi(
    val view: HomeView,
    val pref: AssetSort.Pref = AssetSort.Pref.DEFAULT,
    val refreshing: Boolean,
    val sendReason: String?,
    val prices: UsdPrices = UsdPrices.NONE,
    val walletId: Long = 1,
) {
    val hidden: Set<AssetId> get() = pref.hidden
}

const val RECENT_ROWS = 5

const val RECENT_READ = 10

const val BTC_PRICE_PAIR = "BTC/USD"

const val META_FEES = "fee_estimate"
const val FEE_REFRESH_MS = 120_000L
