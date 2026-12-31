package app.flickwallet.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.R
import app.flickwallet.model.AppModel
import app.flickwallet.model.WalletOnboarding
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.Heading
import app.flickwallet.ui.LoadingArc
import app.flickwallet.ui.Screen
import app.flickwallet.ui.Section

object WorkTags {
    const val SPINNER = "work-spinner"
}

@Composable
fun WorkScreen(nav: Nav, model: AppModel, kind: Route.WorkKind) {
    val step by model.importStep.collectAsStateWithLifecycle()
    val title = if (kind == Route.WorkKind.REKEY) stringResource(R.string.recovery_phrase) else stringResource(R.string.welcome_import)
    fun back() {
        if (kind == Route.WorkKind.IMPORT && step == WalletOnboarding.ImportStep.Checking) {
            model.abandonImportCheck()
            model.forgetPastedPhrase()
            nav.back()
        }
    }
    Screen(pane = title, onBack = { back() }, scroll = false) {
        Section { Heading(title) }
        Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
            LoadingArc(Modifier.testTag(WorkTags.SPINNER), boxSize = 32.dp, stroke = 3.dp)
        }
    }
}
