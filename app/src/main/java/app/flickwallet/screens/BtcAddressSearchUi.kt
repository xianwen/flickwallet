package app.flickwallet.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.flickwallet.ui.AddressGroups
import app.flickwallet.ui.AddressText
import app.flickwallet.ui.FlickTextField
import app.flickwallet.ui.Icon
import app.flickwallet.ui.IconButton
import app.flickwallet.ui.Icons
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.colors

object BtcAddressSearchUi {
    val HIT_INK = Color(0xFF98F8DB)
    val HIT_FILL = Color(0xFF205749)
    val HIT = SpanStyle(color = HIT_INK, background = HIT_FILL)

    const val MAX_GROUPS_PER_LINE = 4

    val FIELD_HEIGHT = 48.dp
    val FIELD_CORNER = 16.dp
    val FIELD_OUTLINE = 1.dp

    val SearchGlyph: ImageVector by lazy {
        ImageVector.Builder("search", 24.dp, 24.dp, 24f, 24f).apply {
            for (d in listOf("M10.5 4 A6.5 6.5 0 1 1 10.49 4 Z", "M15.3 15.3 L20 20")) {
                addPath(
                    PathParser().parsePathString(d).toNodes(),
                    stroke = SolidColor(Color.Black), strokeLineWidth = Shapes.iconStroke,
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()
    }

    fun groupsPerLine(widthPx: Float, groupPx: Float, spacePx: Float): Int {
        if (!(groupPx > 0f)) return MAX_GROUPS_PER_LINE
        val fit = ((widthPx + spacePx) / (groupPx + spacePx)).toInt()
        return fit.coerceIn(1, MAX_GROUPS_PER_LINE)
    }

    fun lines(address: String, hits: List<IntRange>, perLine: Int): List<AnnotatedString> =
        AddressGroups.lines(address, perLine.coerceAtLeast(1)).map { groups ->
            buildAnnotatedString {
                groups.forEachIndexed { i, g ->
                    if (i > 0) append(' ')
                    val at = length
                    append(g.text)
                    val gEnd = g.start + g.text.length - 1
                    for (h in hits) {
                        val from = maxOf(h.first, g.start)
                        val to = minOf(h.last, gEnd)
                        if (from <= to) addStyle(HIT, at + (from - g.start), at + (to - g.start) + 1)
                    }
                }
            }
        }
}

@Composable
fun BtcAddressSearchField(
    query: String,
    onQuery: (String) -> Unit,
    label: String,
    clearLabel: String,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester = remember { FocusRequester() },
) {
    val c = colors
    val keyboard = LocalSoftwareKeyboardController.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(BtcAddressSearchUi.FIELD_CORNER)
    Row(
        modifier.heightIn(min = BtcAddressSearchUi.FIELD_HEIGHT).clip(shape).background(c.sunk)
            .border(BtcAddressSearchUi.FIELD_OUTLINE, if (focused) c.accentText else c.ink3, shape)
            .pointerInput(focusRequester) {
                detectTapGestures {
                    focusRequester.requestFocus()
                    keyboard?.show()
                }
            }
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(BtcAddressSearchUi.SearchGlyph, c.ink2)
        Spacer(Modifier.width(8.dp))
        FlickTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.weight(1f).focusRequester(focusRequester).testTag(BtcAddressSearchTags.FIELD)
                .semantics { contentDescription = label },
            singleLine = true,
            textStyle = ADDRESS_TEXT.copy(color = c.ink),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            interactionSource = interaction,
        )
        if (query.isNotEmpty()) {
            Box(Modifier.testTag(BtcAddressSearchTags.CLEAR)) {
                IconButton(Icons.Close, clearLabel, {
                    onQuery("")
                    focusRequester.requestFocus()
                }, tint = c.ink2)
            }
        } else {
            Spacer(Modifier.width(12.dp))
        }
    }
}

@Composable
fun BtcSearchAddress(address: String, hits: List<IntRange>, modifier: Modifier = Modifier, color: Color = colors.ink) {
    BoxWithConstraints(modifier) {
        val measurer = rememberTextMeasurer()
        val widthPx = with(LocalDensity.current) { maxWidth.toPx() }
        val perLine = remember(widthPx, measurer) {
            val group = measurer.measure("0000", ADDRESS_TEXT, softWrap = false).size.width.toFloat()
            val space = measurer.measure("0000 0000", ADDRESS_TEXT, softWrap = false).size.width - 2 * group
            BtcAddressSearchUi.groupsPerLine(widthPx, group, space)
        }
        val lines = remember(address, hits, perLine) { BtcAddressSearchUi.lines(address, hits, perLine) }
        Column {
            for (l in lines) AddressText(l, ADDRESS_TEXT, color, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
        }
    }
}

object BtcAddressSearchTags {
    const val FIELD = "btc_addr_search_field"
    const val CLEAR = "btc_addr_search_clear"
    const val COUNT = "btc_addr_search_count"
}
