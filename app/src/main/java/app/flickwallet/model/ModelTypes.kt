package app.flickwallet.model

import android.content.SharedPreferences
import app.flickwallet.data.format.HomeView

import app.flickwallet.data.model.AssetId
import app.flickwallet.data.price.UsdPrices
import app.flickwallet.data.store.AssetSort
enum class LockTimeout(@androidx.annotation.StringRes private val labelRes: Int, val ms: Long, @androidx.annotation.StringRes private val shortRes: Int) {
    OFF(app.flickwallet.R.string.lock_off, Long.MAX_VALUE, app.flickwallet.R.string.lock_off),
    IMMEDIATELY(app.flickwallet.R.string.lock_immediately, 0, app.flickwallet.R.string.lock_immediately),
    ONE_MINUTE(app.flickwallet.R.string.lock_one_minute, 60_000, app.flickwallet.R.string.lock_one_minute_short),
    FIVE_MINUTES(app.flickwallet.R.string.lock_five_minutes, 300_000, app.flickwallet.R.string.lock_five_minutes_short),
    ;

    val label: String get() = AppText(labelRes)

    val short: String get() = AppText(shortRes)

    companion object {
        fun read(p: SharedPreferences) = runCatching { valueOf(p.getString("lock", ONE_MINUTE.name)!!) }.getOrDefault(ONE_MINUTE)
    }
}

data class WalletInfo(
    val index: Int,
    val address: String?,
    val id: Long = 1,
    val name: String = "Wallet 1",
    val groupAddress: String? = null,
    val gen: Long = 0,
    val watch: Boolean = false,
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
    val sendReason: SendReason?,
    val prices: UsdPrices = UsdPrices.NONE,
    val walletId: Long = 1,
    val walletGen: Long = 0,
) {
    val hidden: Set<AssetId> get() = pref.hidden
}

const val RECENT_ROWS = 5

const val RECENT_READ = 10

const val BTC_PRICE_PAIR = "BTC/USD"

const val META_FEES = "fee_estimate"
const val FEE_REFRESH_MS = 120_000L
