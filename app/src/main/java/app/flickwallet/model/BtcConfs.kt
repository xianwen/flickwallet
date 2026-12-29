package app.flickwallet.model

import app.flickwallet.R
import app.flickwallet.data.btc.BTC_FINAL_CONFIRMATIONS
import app.flickwallet.data.btc.BtcLedger

internal object BtcConfs {
    fun of(block: Long?, tip: Long?): Long? = if (block == null || tip == null) null else BtcLedger.confirmations(block, tip)

    fun line(block: Long?, tip: Long?): String? = of(block, tip)?.takeIf { it in 1L until BTC_FINAL_CONFIRMATIONS.toLong() }?.let {
        if (it == 1L) AppText(R.string.row_btc_conf_one) else AppText(R.string.row_btc_confs, it.toInt())
    }

    fun final(block: Long?, tip: Long?): Boolean = (of(block, tip) ?: 0L) >= BTC_FINAL_CONFIRMATIONS.toLong()
}
