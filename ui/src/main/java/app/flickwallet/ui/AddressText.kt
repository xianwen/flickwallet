package app.flickwallet.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp

object AddressFace {
    val family: FontFamily = FontFamily.Monospace

    private val TOKEN = Regex("[0-9A-Za-z]*…\u200B?[0-9A-Za-z]{3,}|[0-9A-Za-z]{25,}")

    fun tokens(text: String): List<IntRange> = TOKEN.findAll(text).map { it.range }.toList()

    fun annotate(text: String): AnnotatedString = annotate(AnnotatedString(text))

    fun annotate(text: AnnotatedString): AnnotatedString = buildAnnotatedString {
        append(text)
        tokens(text.text).forEach { addStyle(SpanStyle(fontFamily = family), it.first, it.last + 1) }
    }

    object Input : VisualTransformation {
        override fun filter(text: AnnotatedString): TransformedText = TransformedText(annotate(text), OffsetMapping.Identity)
    }
}

@Composable
internal fun oneLineHeight(style: TextStyle): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(style, density) { with(density) { measurer.measure("0", style, maxLines = 1).size.height.toDp() } }
}

fun TextStyle.address(): TextStyle = copy(fontFamily = AddressFace.family)

@Composable
fun AddressText(
    text: String,
    style: TextStyle = T.body,
    color: Color = colors.ink,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    softWrap: Boolean = true,
    overflow: TextOverflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
) = AddressText(AnnotatedString(text), style, color, modifier, maxLines, softWrap, overflow)

@Composable
fun AddressText(
    text: AnnotatedString,
    style: TextStyle = T.body,
    color: Color = colors.ink,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    softWrap: Boolean = true,
    overflow: TextOverflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
) {
    val styled = remember(text) { AddressFace.annotate(text) }
    BasicText(
        styled,
        modifier.heightIn(min = oneLineHeight(style)),
        style = style.copy(color = color),
        maxLines = maxLines,
        softWrap = softWrap,
        overflow = overflow,
    )
}
