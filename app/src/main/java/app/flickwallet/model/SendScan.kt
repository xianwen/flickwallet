package app.flickwallet.model

import java.math.BigDecimal
import app.flickwallet.R
import app.flickwallet.data.model.AssetId

object SendScan {
    fun refusal(r: Scan.Refused, selected: AssetId?): String = when (r.reason) {
        ScanRefusal.NOT_ADDRESS -> AppText(R.string.send_not_address)
        ScanRefusal.WRONG_CHAIN -> selected?.let { AppText(AddressKind.of(it.chain).needs, it.symbol) } ?: AppText(R.string.send_not_address)
        ScanRefusal.WRONG_ASSET -> AppText(R.string.send_scan_wrong_asset, r.asset?.symbol.orEmpty(), selected?.symbol.orEmpty())
        ScanRefusal.OTHER_NETWORK -> AppText(R.string.send_scan_other_network)
        ScanRefusal.UNKNOWN_TOKEN, ScanRefusal.UNSUPPORTED -> AppText(R.string.send_scan_unsupported)
        ScanRefusal.BAD_AMOUNT -> AppText(R.string.send_invalid_amount)
    }

    enum class AmountStep {
        NONE,

        FILL,

        KEEP,

        ASK,
    }

    fun amountStep(scanned: String?, current: String): AmountStep {
        if (scanned == null) return AmountStep.NONE
        val c = current.trim()
        if (c.isEmpty()) return AmountStep.FILL
        val same = runCatching { BigDecimal(c).compareTo(BigDecimal(scanned)) == 0 }.getOrDefault(false)
        return if (same) AmountStep.KEEP else AmountStep.ASK
    }
}
