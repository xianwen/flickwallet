package app.flickwallet.fee

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.flickwallet.ui.LabelValue

@Composable
fun FeeRow(label: String, fee: FeeDisplay?, fit: Pair<String, String>? = null, style: FeeRowStyle = FeeRowStyle.Split, splitGap: Dp = 16.dp) {
    when (style) {
        FeeRowStyle.Split -> {
            val r = FeeRowText.of(label, fee)
            LabelValue(
                r.label, r.value,
                valueSuffix = r.suffix, suffixSpoken = r.suffixSpoken, spoken = r.stateSpoken, live = true, fit = fit, splitGap = splitGap,
            )
        }
    }
}
