package app.flickwallet.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

fun spokenAmount(text: String): String =
    text.replace(Regex("(?<=[0-9])\u00A0(?=[0-9])"), "").replace("< $0.01", "less than 1 cent").replace("< ", "less than ").replace(' ', ' ')

fun Modifier.speaksAmount(amount: String): Modifier = semantics { contentDescription = spokenAmount(amount) }
