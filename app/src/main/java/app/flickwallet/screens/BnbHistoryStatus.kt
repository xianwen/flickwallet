package app.flickwallet.screens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.core.ChainKind
import app.flickwallet.core.Network
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.sync.BnbScope
import app.flickwallet.data.sync.HistoryCoverage
import app.flickwallet.model.AppModel
import app.flickwallet.model.HistoryText
import app.flickwallet.ui.LinkButton
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

internal fun bnbScopes(assets: Collection<AssetId>): Set<BnbScope> =
    assets.filter { it.chain == ChainKind.BNB }.mapTo(LinkedHashSet()) { if (it.pegged) BnbScope.TOKENS else BnbScope.NATIVE }

@Composable
internal fun bnbCoverage(model: AppModel, walletId: Long?, address: String?, scopes: Set<BnbScope>): HistoryCoverage? {
    if (model.coreNetwork != Network.MAINNET || walletId == null || address == null || scopes.isEmpty()) return null
    val sync = remember(walletId, address) { model.bnb.wallet(walletId, address) }
    val history by sync.history.collectAsStateWithLifecycle()
    val h = history
    return HistoryText.combine(scopes.map { h?.coverage(it) ?: HistoryCoverage.LOADING })
}

@Composable
internal fun bnbCoverage(model: AppModel, scopes: Set<BnbScope>): HistoryCoverage? {
    val wallet by model.wallet.collectAsStateWithLifecycle()
    return bnbCoverage(model, wallet?.id, wallet?.address, scopes)
}

@Composable
internal fun StaleHistoryLine(onRetry: () -> Unit, online: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(BnbHistoryTags.STALE),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(HistoryText.STALE, T.body, colors.ink2, Modifier.weight(1f))
        if (online) {
            Spacer(Modifier.width(12.dp))
            LinkButton(HistoryText.TRY_AGAIN, onRetry)
        }
    }
}

object BnbHistoryTags {
    const val STALE = "history-stale"
}
