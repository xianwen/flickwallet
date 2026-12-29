package app.flickwallet.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

fun spokenAmount(text: String, words: UiWords = UiWords()): String =
    text.replace(Regex("(?<=[0-9])\u00A0(?=[0-9])"), "").replace(SUB_CENT, words.lessThanCent).replace("< ", words.lessThan + " ").replace(' ', ' ')

private val SUB_CENT = Regex("<\u00A0(?:US)?\\$0\\.01")

fun Modifier.speaksAmount(amount: String, words: UiWords = UiWords()): Modifier = semantics { contentDescription = spokenAmount(amount, words) }
