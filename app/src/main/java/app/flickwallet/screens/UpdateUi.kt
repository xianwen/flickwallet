package app.flickwallet.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import app.flickwallet.Clipboard
import app.flickwallet.model.UpdateUi
import app.flickwallet.ui.Icons
import app.flickwallet.ui.NavRow
import app.flickwallet.ui.RowTile
import app.flickwallet.ui.colors

internal object UpdateText {
    const val SITE = "https://flickwallet.app/"
    const val ACTION = "Update"
    const val ACTION_SPOKEN = "Update, opens flickwallet.app"
    const val LINK_COPIED = "Link copied"
    const val CHECK = "Check for updates"
    const val CHECKING = "Checking"
    const val UP_TO_DATE = "Up to date"
    const val FAILED = "Couldn't check"
    const val AVAILABLE = "Update available"

    fun banner(version: String) = "Version $version is available"

    fun manual(m: UpdateUi.Manual): String? = when (m) {
        UpdateUi.Manual.IDLE -> null
        UpdateUi.Manual.CHECKING -> CHECKING
        UpdateUi.Manual.UP_TO_DATE -> UP_TO_DATE
        UpdateUi.Manual.FAILED -> FAILED
    }
}

internal fun openSite(context: Context): Boolean {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(UpdateText.SITE)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        Clipboard.copyText(context, "Flick Wallet", UpdateText.SITE)
        false
    }
}

@Composable
internal fun UpdateBanner(version: String, copied: Boolean, onUpdate: () -> Unit, onClose: () -> Unit) {
    HomePromptRow(
        text = if (copied) UpdateText.LINK_COPIED else UpdateText.banner(version),
        action = UpdateText.ACTION,
        actionSpoken = UpdateText.ACTION_SPOKEN,
        onAction = onUpdate,
        onClose = onClose,
    )
}

@Composable
internal fun UpdateRows(state: UpdateUi, copied: Boolean, onCheck: () -> Unit, onOpen: () -> Unit) {
    val v = state.available
    if (v == null) {
        NavRow(UpdateText.CHECK, UpdateText.manual(state.manual), onClick = onCheck, chevron = false, leading = { RowTile(Icons.CheckCircle) })
    } else {
        NavRow(
            UpdateText.AVAILABLE, if (copied) UpdateText.LINK_COPIED else v, onClick = onOpen,
            valueColor = colors.accentText, leading = { RowTile(Icons.External) },
        )
    }
}
