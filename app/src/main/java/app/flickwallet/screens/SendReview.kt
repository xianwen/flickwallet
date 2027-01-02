package app.flickwallet.screens

import androidx.compose.ui.res.stringResource
import app.flickwallet.R
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import app.flickwallet.ui.Gap
import app.flickwallet.ui.LoadingArc
import app.flickwallet.ui.Snack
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
    checking: Boolean = false,
    showFailure: Boolean = false,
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
            NetworkCheckStrip(checking, status?.unavailable?.takeIf { showFailure }, status?.retry ?: {})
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

@Composable
internal fun NetworkCheckStrip(checking: Boolean, failed: String?, onRetry: () -> Unit) {
    when {
        checking -> {
            val words = stringResource(R.string.review_checking_network)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(8.dp)).background(colors.snackBg)
                    .padding(horizontal = 16.dp, vertical = 14.dp).testTag(REVIEW_CHECKING)
                    .semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                        progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LoadingArc(Modifier.testTag(REVIEW_CHECKING_ARC))
                Spacer(Modifier.width(12.dp))
                Txt(words, T.uiRegular, colors.snackInk)
            }
            Gap(8.dp)
        }
        failed != null -> {
            Snack(failed, stringResource(R.string.action_try_again), onRetry, Modifier.testTag(REVIEW_CHECK_FAILED))
            Gap(8.dp)
        }
    }
}

internal const val REVIEW_CHECKING = "review-checking"
internal const val REVIEW_CHECKING_ARC = "review-checking-arc"
internal const val REVIEW_CHECK_FAILED = "review-check-failed"
