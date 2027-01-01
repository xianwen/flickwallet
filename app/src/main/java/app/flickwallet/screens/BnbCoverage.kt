package app.flickwallet.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.R
import app.flickwallet.core.Network
import app.flickwallet.data.model.AssetId
import app.flickwallet.model.AppModel
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import java.text.NumberFormat

@Composable
internal fun BnbCoverage(model: AppModel, selected: AssetId?, emptyRange: Boolean, retry: () -> Unit) {
    if (model.coreNetwork != Network.MAINNET) return
    val wallet by model.wallet.collectAsStateWithLifecycle()
    val account = wallet ?: return
    val address = account.address ?: return
    val sync = remember(account.id, address) { model.bnb.wallet(account.id, address) }
    val history by sync.history.collectAsStateWithLifecycle()
    val state = history
    val native = selected == AssetId.BNB
    val range = state?.tokenBlocks
    val gap = state?.newerGap ?: state?.failedWindow
    val needsRetry = state != null && (range == null || state.head == null || gap != null)
    fun blocks(blocks: LongRange): String {
        val fmt = NumberFormat.getIntegerInstance()
        return "\u2066${fmt.format(blocks.first)}–${fmt.format(blocks.last)}\u2069"
    }
    val prose = T.uiRegular.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Content)
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).testTag("bnb-coverage")) {
        Row(Modifier.fillMaxWidth()) {
            Txt(stringResource(if (native) R.string.bnb_local else R.string.bnb_partial), T.body, colors.warn, Modifier.weight(1f))
            if (!native && needsRetry) {
                Txt(stringResource(R.string.action_try_again), T.body, colors.accentText,
                    Modifier.clickable(onClick = retry).testTag("bnb-retry"))
            }
        }
        if (native) {
            Txt(stringResource(R.string.bnb_native_missing), prose, colors.ink2)
        } else {
            val coverage = when {
                state == null -> stringResource(R.string.bnb_checking)
                range == null -> stringResource(R.string.bnb_unavailable)
                else -> stringResource(R.string.bnb_scanned, blocks(range))
            }
            Txt(coverage, prose, colors.ink2)
            if (range != null && gap != null) Txt(stringResource(R.string.bnb_gap, blocks(gap)), prose, colors.ink2)
            if (range != null && state.head == null) Txt(stringResource(R.string.bnb_unknown), prose, colors.ink2)
            Txt(stringResource(R.string.bnb_limits), prose, colors.ink2)
            if (range != null && emptyRange && !needsRetry) Txt(stringResource(R.string.bnb_empty), T.body, colors.ink2)
        }
    }
}
