package app.flickwallet.screens

import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember

internal fun shownPage(position: Float, count: Int): Int = kotlin.math.floor(position + 0.5f).toInt().coerceIn(0, count - 1)

@Composable
internal fun PagerState.rememberShownPage(): State<Int> =
    remember(this) { derivedStateOf { shownPage(currentPage + currentPageOffsetFraction, pageCount) } }
