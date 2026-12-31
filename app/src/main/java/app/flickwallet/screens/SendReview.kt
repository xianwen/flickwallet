package app.flickwallet.screens

import androidx.compose.ui.res.stringResource
import app.flickwallet.R
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Screen
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

@Composable
internal fun ReviewFrame(
    pane: String,
    title: String,
    signing: Boolean,
    onBack: () -> Unit,
    sendError: String?,
    keyInvalidated: Boolean,
    reviewLines: Boolean = true,
    status: SendStatusUi? = null,
    buttons: @Composable ColumnScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Screen(
        pane = pane,
        title = title,
        onBack = onBack,
        backEnabled = !signing,
        moreHint = true,
        chip = status?.chipView,
        bottom = {
            status?.bottom?.invoke()
            if (reviewLines) NothingSentLines(sendError, keyInvalidated)
            buttons()
        },
        content = content,
    )
}

@Composable
private fun NothingSentLines(sendError: String?, keyInvalidated: Boolean) {
    sendError?.let {
        Txt(it, T.uiRegular, colors.danger)
        Gap(8.dp)
    }
    if (keyInvalidated) {
        Txt(stringResource(R.string.review_enter_phrase), T.uiRegular, colors.ink)
        Gap(8.dp)
    }
}
