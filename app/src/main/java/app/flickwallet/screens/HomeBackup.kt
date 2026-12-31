package app.flickwallet.screens

import app.flickwallet.nav.openBackup
import androidx.compose.ui.res.stringResource
import app.flickwallet.R
import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.flickwallet.model.AppModel
import app.flickwallet.model.PhraseReveal
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.SecondaryButton
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.Sheet
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

object BackupTags {
    const val CARD = "backup-card"
    const val SHEET_BACK_UP = "backup-sheet-back-up"
    const val SHEET_RECEIVE = "backup-sheet-receive"
}

@Composable
internal fun BackupCard(onClick: () -> Unit) {
    Row(
        Modifier.padding(horizontal = Shapes.homeCardInset).fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp))
            .background(colors.warnSoft).testTag(BackupTags.CARD)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 16.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Shield, colors.warn, 22.dp)
        Spacer(Modifier.width(12.dp))
        Txt(stringResource(R.string.backup_wallet), T.bodyMedium, colors.warn, Modifier.weight(1f).padding(vertical = 8.dp))
        Icon(Icons.Chevron, colors.warn, 20.dp)
    }
}

@Composable
internal fun ReceiveReminderSheet(onBackUp: () -> Unit, onReceive: () -> Unit, onClose: () -> Unit) {
    Sheet(title = stringResource(R.string.backup_wallet), onClose = onClose, plain = true) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Shapes.gutter)) {
            Gap(20.dp)
            PrimaryButton(stringResource(R.string.backup_back_up), onBackUp, Modifier.fillMaxWidth().testTag(BackupTags.SHEET_BACK_UP))
            Gap(12.dp)
            SecondaryButton(stringResource(R.string.backup_receive_anyway), onReceive, Modifier.fillMaxWidth().testTag(BackupTags.SHEET_RECEIVE))
        }
    }
}

internal suspend fun beginBackup(nav: Nav, model: AppModel, activity: Activity, groupId: Long, end: Route.BackupEnd) {
    when (val r = model.startBackup(activity, groupId)) {
        is PhraseReveal.Words -> nav.openBackup(end, r.words)
        is PhraseReveal.KeyChanged -> openKeyChanged(nav, model, r.walletId)
        else -> Unit
    }
}
