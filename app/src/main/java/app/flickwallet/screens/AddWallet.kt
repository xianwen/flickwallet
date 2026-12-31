package app.flickwallet.screens

import app.flickwallet.nav.openImport
import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import app.flickwallet.R
import app.flickwallet.model.AppModel
import app.flickwallet.model.AppText
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.Screen
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import kotlinx.coroutines.launch

object AddWalletTags {
    const val CREATE = "add-wallet-create"
    const val IMPORT = "add-wallet-import"
}

@Composable
fun AddWalletScreen(nav: Nav, model: AppModel, activity: Activity?) {
    val create = rememberCreateWallet(nav, model, activity)
    val title = AppText(R.string.add_wallet)
    Screen(pane = title, title = title, onBack = { nav.back() }) {
        Gap(16.dp)
        ActionCard(AppText(R.string.add_wallet_create), Icons.Plus, create, AddWalletTags.CREATE)
        Gap(12.dp)
        ActionCard(AppText(R.string.add_wallet_import), Icons.Import, { nav.openImport() }, AddWalletTags.IMPORT)
    }
}

@Composable
internal fun rememberCreateWallet(nav: Nav, model: AppModel, activity: Activity?): () -> Unit {
    val scope = rememberCoroutineScope()
    var creating by remember { mutableStateOf(false) }
    return {
        if (activity != null && !creating) {
            creating = true
            scope.launch {
                try {
                    if (model.createNow(activity) == AppModel.SaveResult.Ok) nav.reset(Route.Home)
                } finally {
                    creating = false
                }
            }
        }
    }
}

@Composable
private fun ActionCard(label: String, icon: ImageVector, onClick: () -> Unit, tag: String) {
    val shape = RoundedCornerShape(Shapes.card)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Shapes.cardInset).clip(shape).background(colors.sunk)
            .testTag(tag).clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 88.dp).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(colors.accentSoft).clearAndSetSemantics { },
            contentAlignment = Alignment.Center,
        ) { Icon(icon, colors.accentText, 24.dp) }
        Spacer(Modifier.width(16.dp))
        Txt(label, T.title, colors.ink, Modifier.weight(1f))
        Icon(Icons.Chevron, colors.ink3, 20.dp, Modifier.padding(start = 8.dp))
    }
}
