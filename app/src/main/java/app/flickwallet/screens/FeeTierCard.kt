package app.flickwallet.screens

import app.flickwallet.ui.ButtonAction
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.flickwallet.ui.Card
import app.flickwallet.ui.RadioDot
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.model.spokenAmount

data class FeeTier<K>(val key: K, val name: String, val rate: String?, val time: String?, val main: String, val sub: String?, val enabled: Boolean = true, val timeSpoken: String? = null)

@Composable
private fun narrow(): Boolean = windowWidthDp().value / LocalDensity.current.fontScale < 330f

@Composable
fun <K> FeeTierCard(group: String, tiers: List<FeeTier<K>>, selected: K, onPick: (K) -> Unit, enabled: Boolean) {
    val one = tiers.size == 1
    val narrow = narrow()
    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = group }) {
        Card(rowPad = 16.dp) {
            tiers.forEach { t ->
                val on = t.key == selected
                val pick = ButtonAction.of(enabled && t.enabled, { onPick(t.key) })
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 60.dp)
                        .then(if (one) Modifier else Modifier.selectable(on, enabled = pick.enabled, role = Role.RadioButton, onClick = pick.click))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!one) {
                        RadioDot(on)
                        Spacer(Modifier.width(12.dp))
                    }
                    TierText(t, one, narrow, Modifier.weight(1f).clearAndSetSemantics { contentDescription = spoken(t, one) })
                }
            }
        }
    }
}

internal fun spoken(t: FeeTier<*>, one: Boolean): String =
    listOfNotNull(t.name.takeIf { !one }, t.rate, t.timeSpoken ?: t.time, spokenAmount(t.main), t.sub?.let { spokenAmount(it) }).joinToString(", ")

@Composable
private fun TierText(t: FeeTier<*>, one: Boolean, narrow: Boolean, modifier: Modifier) {
    val name = if (one) (t.time ?: t.rate ?: "") else t.name
    val rateOnLineOne = if (one) (if (t.time != null) t.rate else null) else if (!narrow && t.time == null) t.rate else null
    val lineTwo = when {
        one -> null
        else -> listOfNotNull(t.time, t.rate).joinToString("  ").ifEmpty { null }.takeIf { narrow || t.time != null }
    }
    if (narrow && !one) {
        Column(modifier) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(name, T.body, colors.ink, Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Txt(t.main, T.body.copy(textAlign = TextAlign.End), colors.ink, maxLines = 1)
            }
            lineTwo?.let { Txt(it, T.meta, colors.ink2) }
            t.sub?.let { Txt(it, T.meta.copy(textAlign = TextAlign.End), colors.ink2, Modifier.fillMaxWidth(), maxLines = 1) }
        }
        return
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Txt(name, T.body, colors.ink)
                rateOnLineOne?.let { Spacer(Modifier.width(8.dp)); Txt(it, T.meta, colors.ink2, maxLines = 1) }
            }
            if (t.time != null && t.rate != null) {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    Txt(t.time, T.meta, colors.ink2, maxLines = 1)
                    Txt(t.rate, T.meta, colors.ink2, maxLines = 1)
                }
            } else {
                lineTwo?.let { Txt(it, T.meta, colors.ink2) }
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Txt(t.main, T.body.copy(textAlign = TextAlign.End), colors.ink, maxLines = 1)
            t.sub?.let { Txt(it, T.meta.copy(textAlign = TextAlign.End), colors.ink2, maxLines = 1) }
        }
    }
}
