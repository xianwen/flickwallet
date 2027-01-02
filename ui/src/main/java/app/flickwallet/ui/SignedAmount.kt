package app.flickwallet.ui

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow

object SignedAmount {
    data class Sign(val size: Float, val raise: Float, val weight: FontWeight)

    val ROW = Sign(15f / 17f, 0.7f / 17f, FontWeight.Normal)
    val DETAIL = Sign(34f / 40f, 2f / 40f, FontWeight.Medium)

    fun signed(text: String): Boolean = text.startsWith('+') || text.startsWith('−')

    fun annotate(text: String, style: TextStyle, sign: Sign): AnnotatedString = buildAnnotatedString {
        if (!signed(text)) {
            append(text)
            return@buildAnnotatedString
        }
        pushStyle(
            SpanStyle(
                fontSize = style.fontSize * sign.size,
                fontWeight = sign.weight,
                baselineShift = BaselineShift(sign.raise / sign.size),
            ),
        )
        append(text[0])
        pop()
        append(text, 1, text.length)
    }
}

@Composable
fun AmountTxt(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    sign: SignedAmount.Sign = SignedAmount.ROW,
    maxLines: Int = Int.MAX_VALUE,
    strike: Boolean = false,
) {
    if (!SignedAmount.signed(text)) return Txt(text, style, color, modifier, maxLines = maxLines, strike = strike)
    val styled = remember(text, style.fontSize, sign) { SignedAmount.annotate(text, style, sign) }
    val overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis
    BasicText(
        styled, modifier,
        style = style.copy(color = color, textDirection = androidx.compose.ui.text.style.TextDirection.Ltr, textDecoration = if (strike) TextDecoration.LineThrough else null),
        maxLines = maxLines, overflow = overflow,
    )
}
