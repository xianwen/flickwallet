package app.flickwallet.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.flickwallet.R
import app.flickwallet.model.AppText
import app.flickwallet.ui.LinkButton
import app.flickwallet.ui.LoadingArc
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

internal object WalletListTags {
    const val STATUS = "startup-wallet-list-unavailable"
    const val RETRY = "startup-wallet-list-retry"
    const val CARD = "startup-wallet-list-card"
}

@Composable
internal fun ColumnScope.WalletListUnavailable(
    onRetry: () -> Unit,
    retrying: Boolean,
    failures: Int,
    announce: ((String) -> Unit)? = null,
) {
    val view = LocalView.current
    val status = AppText(R.string.wallet_list_unavailable)
    val seen = remember { intArrayOf(failures) }
    LaunchedEffect(failures) {
        if (failures > seen[0]) {
            seen[0] = failures
            (announce ?: { text: String -> view.announceForAccessibility(text) })(status)
        }
    }
    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
        HomeCard(WalletListTags.CARD) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = SLOT_HEIGHT).padding(horizontal = Shapes.cardPad, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Txt(
                    status, T.body, colors.ink2,
                    Modifier.weight(1f).testTag(WalletListTags.STATUS).semantics { liveRegion = LiveRegionMode.Polite },
                )
                Spacer(Modifier.width(12.dp))
                if (retrying) {
                    LoadingArc()
                    Spacer(Modifier.width(12.dp))
                }
                LinkButton(
                    AppText(R.string.action_try_again),
                    { if (!retrying) onRetry() },
                    enabled = !retrying,
                    modifier = Modifier.testTag(WalletListTags.RETRY),
                )
            }
        }
    }
}
