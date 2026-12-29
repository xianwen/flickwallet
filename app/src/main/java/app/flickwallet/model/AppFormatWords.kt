package app.flickwallet.model

import app.flickwallet.R
import app.flickwallet.data.format.FormatWords

object AppFormatWords {
    val current: FormatWords get() = FormatWords(
        yesterdayAt = AppText(R.string.notify_yesterday_at),
        today = AppText(R.string.day_today_lower),
        yesterday = AppText(R.string.day_yesterday_lower),
        total = AppText(R.string.home_total),
        ether = AppText(R.string.home_ether),
        priceFrom = AppText(R.string.format_price_from),
        sending = AppText(R.string.format_sending),
        noAnswer = AppText(R.string.format_no_answer),
        receiving = AppText(R.string.format_receiving),
        onNetwork = AppText(R.string.asset_on_network),
    )
}
