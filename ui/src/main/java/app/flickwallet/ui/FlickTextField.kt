package app.flickwallet.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation

@Composable
fun FlickTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = TextStyle.Default,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    onTextLayout: (TextLayoutResult) -> Unit = {},
    interactionSource: MutableInteractionSource? = null,
    decorationBox: @Composable (innerTextField: @Composable () -> Unit) -> Unit = @Composable { innerTextField -> innerTextField() },
) = BasicTextField(
    value = value,
    onValueChange = onValueChange,
    modifier = modifier.semantics { contentDataType = ContentDataType.None },
    enabled = enabled,
    readOnly = readOnly,
    textStyle = textStyle,
    keyboardOptions = keyboardOptions,
    keyboardActions = keyboardActions,
    singleLine = singleLine,
    maxLines = maxLines,
    minLines = minLines,
    visualTransformation = visualTransformation,
    onTextLayout = onTextLayout,
    interactionSource = interactionSource,
    cursorBrush = SolidColor(LocalFlickColors.current.caret),
    decorationBox = decorationBox,
)

data class CaretBand(val lineHeight: Float, val height: Float) {
    fun stops(): Pair<Float, Float>? {
        if (!(lineHeight > 0f) || !(height > 0f) || height >= lineHeight) return null
        val a = (lineHeight - height) / 2f / lineHeight
        return a to 1f - a
    }
}

fun caretBrush(color: Color, band: CaretBand?): Brush {
    if (band == null) return SolidColor(color)
    val (a, b) = band.stops() ?: return SolidColor(color)
    return CaretBandBrush(color, band.lineHeight, a, b)
}

private class CaretBandBrush(private val color: Color, private val line: Float, private val a: Float, private val b: Float) : ShaderBrush() {
    override fun createShader(size: Size): Shader = LinearGradientShader(
        from = Offset(0f, 0f), to = Offset(0f, line),
        colors = listOf(Color.Transparent, Color.Transparent, color, color, Color.Transparent, Color.Transparent),
        colorStops = listOf(0f, a, a, b, b, 1f),
        tileMode = TileMode.Repeated,
    )
    override fun equals(other: Any?) = other is CaretBandBrush && other.color == color && other.line == line && other.a == a && other.b == b
    override fun hashCode() = ((color.hashCode() * 31 + line.hashCode()) * 31 + a.hashCode()) * 31 + b.hashCode()
}

@Composable
fun FlickTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = TextStyle.Default,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    onTextLayout: (TextLayoutResult) -> Unit = {},
    interactionSource: MutableInteractionSource? = null,
    caretBand: CaretBand? = null,
    decorationBox: @Composable (innerTextField: @Composable () -> Unit) -> Unit = @Composable { innerTextField -> innerTextField() },
) = BasicTextField(
    value = value,
    onValueChange = onValueChange,
    modifier = modifier.semantics { contentDataType = ContentDataType.None },
    enabled = enabled,
    readOnly = readOnly,
    textStyle = textStyle,
    keyboardOptions = keyboardOptions,
    keyboardActions = keyboardActions,
    singleLine = singleLine,
    maxLines = maxLines,
    minLines = minLines,
    visualTransformation = visualTransformation,
    onTextLayout = onTextLayout,
    interactionSource = interactionSource,
    cursorBrush = caretBrush(LocalFlickColors.current.caret, caretBand),
    decorationBox = decorationBox,
)
