package app.flickwallet.model

import app.flickwallet.data.btc.BTC_FINAL_CONFIRMATIONS
import app.flickwallet.data.btc.BtcLedger

internal object BtcConfs {
    fun of(block: Long?, tip: Long?): Long? = if (block == null || tip == null) null else BtcLedger.confirmations(block, tip)

    fun final(block: Long?, tip: Long?): Boolean = (of(block, tip) ?: 0L) >= BTC_FINAL_CONFIRMATIONS.toLong()
}
