package app.flickwallet.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val Plex = FontFamily(
    Font(R.font.plex_sans_var, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.plex_sans_var, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(R.font.plex_sans_var, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
)

object T {
    private fun s(size: TextUnit, weight: FontWeight = FontWeight.Normal, line: TextUnit = size * 1.35f) =
        TextStyle(fontFamily = Plex, fontSize = size, fontWeight = weight, lineHeight = line, fontFeatureSettings = "tnum")

    val group = s(TypeSizes.group, FontWeight.SemiBold)
    val meta = s(TypeSizes.meta)
    val ui = s(TypeSizes.ui, FontWeight.Medium)
    val uiRegular = s(TypeSizes.ui)
    val body = s(TypeSizes.body)
    val bodyMedium = s(TypeSizes.body, FontWeight.Medium)
    val title = s(TypeSizes.title, FontWeight.Medium)
    val titleRegular = s(TypeSizes.title)
    val screen = s(TypeSizes.screen, FontWeight.SemiBold, 30.sp)
    val input = s(TypeSizes.input, FontWeight.SemiBold, 40.sp)
    val big = s(TypeSizes.big, FontWeight.SemiBold, 46.sp)
}

val colors: FlickColors
    @Composable @ReadOnlyComposable get() = LocalFlickColors.current

fun TextStyle.c(color: Color) = copy(color = color)
