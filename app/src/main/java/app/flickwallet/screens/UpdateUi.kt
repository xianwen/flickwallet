package app.flickwallet.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.core.net.toUri
import app.flickwallet.Clipboard
import app.flickwallet.R
import app.flickwallet.model.AppText
import app.flickwallet.model.UpdateUi
import app.flickwallet.ui.Icons
import app.flickwallet.ui.NavRow
import app.flickwallet.ui.RowTile
import app.flickwallet.ui.colors

internal object UpdateText {
    const val SITE = "https://flickwallet.app/"
    val ACTION: String get() = AppText(R.string.update_action)
    val ACTION_SPOKEN: String get() = AppText(R.string.update_action_spoken)
    val LINK_COPIED: String get() = AppText(R.string.update_link_copied)
    val CHECK: String get() = AppText(R.string.update_check)
    val CHECKING: String get() = AppText(R.string.update_checking)
    val UP_TO_DATE: String get() = AppText(R.string.update_up_to_date)
    val FAILED: String get() = AppText(R.string.update_failed)
    val AVAILABLE: String get() = AppText(R.string.update_available)

    fun banner(version: String) = AppText(R.string.update_banner, version)

    fun manual(m: UpdateUi.Manual): String? = when (m) {
        UpdateUi.Manual.IDLE -> null
        UpdateUi.Manual.CHECKING -> CHECKING
        UpdateUi.Manual.UP_TO_DATE -> UP_TO_DATE
        UpdateUi.Manual.FAILED -> FAILED
    }
}

internal fun openSite(context: Context): Boolean {
    val intent = Intent(Intent.ACTION_VIEW, UpdateText.SITE.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
