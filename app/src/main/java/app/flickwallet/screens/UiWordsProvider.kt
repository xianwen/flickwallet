package app.flickwallet.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.res.stringResource
import app.flickwallet.R
import app.flickwallet.ui.LocalUiWords
import app.flickwallet.ui.UiWords

@Composable
fun uiWords(): UiWords = UiWords(
    on = stringResource(R.string.ui_on),
    off = stringResource(R.string.ui_off),
    disabled = stringResource(R.string.ui_disabled),
    disabledBecause = stringResource(R.string.ui_disabled_because),
    unavailableBecause = stringResource(R.string.ui_unavailable_because),
    close = stringResource(R.string.action_close),
    back = stringResource(R.string.ui_back),
    cancel = stringResource(R.string.action_cancel),
    dragHandle = stringResource(R.string.ui_drag_handle),
    expand = stringResource(R.string.ui_expand),
    collapse = stringResource(R.string.ui_collapse),
    addressEnding = stringResource(R.string.ui_address_ending),
    lessThanCent = stringResource(R.string.fee_less_than_cent_spoken),
    lessThan = stringResource(R.string.ui_less_than),
    yourWallet = stringResource(R.string.ui_your_wallet),
    whoYourWallet = stringResource(R.string.ui_who_your_wallet),
)

@Composable
fun ProvideUiWords(content: @Composable () -> Unit) = CompositionLocalProvider(LocalUiWords provides uiWords(), content = content)
