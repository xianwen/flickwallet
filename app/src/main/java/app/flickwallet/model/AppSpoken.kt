package app.flickwallet.model

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.flickwallet.R
import app.flickwallet.ui.UiWords

object AppUiWords {
    val spoken: UiWords get() = UiWords(
        lessThanCent = AppText(R.string.fee_less_than_cent_spoken),
        lessThan = AppText(R.string.ui_less_than),
    )
}

fun spokenAmount(text: String): String = app.flickwallet.ui.spokenAmount(text, AppUiWords.spoken)

fun Modifier.speaksAmount(amount: String): Modifier = semantics { contentDescription = spokenAmount(amount) }
