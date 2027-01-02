package app.flickwallet.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun NameWithAddress(
    name: String,
    snippet: String,
    modifier: Modifier = Modifier,
    style: TextStyle = T.meta,
    nameColor: Color = colors.accentText,
    snippetColor: Color = colors.ink2,
    wallet: Boolean = true,
    stack: Boolean = false,
) {
    val scale = LocalDensity.current.fontScale
    val glyphGap = with(LocalDensity.current) { 4.dp.roundToPx() }
    Layout(
        modifier = modifier,
        content = {
            if (wallet) Icon(Icons.Wallet, nameColor, 16.dp * scale, Modifier.layoutId(GLYPH).then(if (stack) Modifier.padding(top = 2.dp * scale) else Modifier))
            Txt(name, style.copy(fontWeight = FontWeight.Medium), nameColor, Modifier.layoutId(NAME), maxLines = if (stack) 2 else 1)
            Txt(SEPARATOR, style, snippetColor, Modifier.layoutId(SEP), maxLines = 1, speak = false)
            AddressText(snippet, style, snippetColor, Modifier.layoutId(SNIPPET))
        },
    ) { ms, cs ->
        val loose = cs.copy(minWidth = 0, minHeight = 0)
        fun part(id: String) = ms.firstOrNull { it.layoutId == id }
        val maxW = cs.maxWidth
        val g = part(GLYPH)?.measure(loose)
        val lead = g?.let { it.width + glyphGap } ?: 0
        val s = part(SEP)!!.measure(loose)
        val a = part(SNIPPET)!!.measure(loose.copy(maxWidth = maxW))
        val nameMeasurable = part(NAME)!!
        val nameFull = nameMeasurable.maxIntrinsicWidth(Int.MAX_VALUE)
        val left = maxW - lead - s.width - a.width
        val oneLine = nameFull <= left
        if (oneLine) {
            val n = nameMeasurable.measure(loose.copy(maxWidth = left.coerceAtLeast(0)))
            val h = maxOf(g?.height ?: 0, n.height, s.height, a.height)
            layout(maxOf(cs.minWidth, lead + n.width + s.width + a.width), h) {
                var x = 0
                g?.placeRelative(x, (h - g.height) / 2); x += lead
                n.placeRelative(x, (h - n.height) / 2); x += n.width
                s.placeRelative(x, (h - s.height) / 2); x += s.width
                a.placeRelative(x, (h - a.height) / 2)
            }
        } else {
            val n = nameMeasurable.measure(loose.copy(maxWidth = (maxW - lead).coerceAtLeast(0)))
            val top = maxOf(g?.height ?: 0, n.height)
            layout(maxOf(cs.minWidth, lead + n.width, a.width), top + a.height) {
                g?.placeRelative(0, if (stack) 0 else (top - g.height) / 2)
                n.placeRelative(lead, if (stack) 0 else (top - n.height) / 2)
                a.placeRelative(0, top)
            }
        }
    }
}

fun nameSnippet(address: String, form: AddressForm = AddressForm.TIGHT): String =
    (if (form == AddressForm.FULL) AddressForm.TIGHT else form).of(address)

fun spokenNameWithAddress(name: String, address: String, words: UiWords = UiWords()): String =
    name + ", " + spokenShortAddress(address, words)

const val SEPARATOR = " · "

private const val GLYPH = "glyph"
private const val NAME = "name"
private const val SEP = "sep"
private const val SNIPPET = "snippet"
