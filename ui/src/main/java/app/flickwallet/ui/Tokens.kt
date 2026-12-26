package app.flickwallet.ui

import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable
data class FlickColors(
    val page: Color,
    val surface: Color,
    val sunk: Color,
    val mutedBg: Color,
    val ink: Color,
    val ink2: Color,
    val ink3: Color,
    val line: Color,
    val lineStrong: Color,
    val accent: Color,
    val accentPress: Color,
    val accentText: Color,
    val accentSoft: Color,
    val doneDot: Color,
    val doneCheck: Color,
    val danger: Color,
    val dangerSoft: Color,
    val warn: Color,
    val warnSoft: Color,
    val skeleton: Color,
    val frame: Color,
    val raised: Color,
    val snackBg: Color,
    val snackInk: Color,
    val bgTop: Color,
    val bgBottom: Color,
    val inGreen: Color,
    val chip: Color,
    val field: Color,
    val handle: Color,
    val cardOutline: Color,
    val caret: Color,
)

val LightColors = FlickColors(
    page = Color(0xFFF6F8FA), surface = Color(0xFFF6F8FA), sunk = Color(0xFFFFFFFF), mutedBg = Color(0xFFDFE7EE),
    ink = Color(0xFF15191E), ink2 = Color(0xFF4A5561), ink3 = Color(0xFF5F6B76),
    line = Color(0xFFDCE1E5), lineStrong = Color(0xFF7B8790),
    accent = Color(0xFF0B6B4F), accentPress = Color(0xFF08553F), accentText = Color(0xFF0B6B4F), accentSoft = Color(0xFFE3F1EC),
    doneDot = Color(0xFF0B6B4F), doneCheck = Color(0xFFFFFFFF),
    danger = Color(0xFFA8241A), dangerSoft = Color(0xFFFDECE9), warn = Color(0xFF6F4700), warnSoft = Color(0xFFFFF3D6),
    skeleton = Color(0xFFE6EAED), frame = Color(0xFFCFD6DB), raised = Color(0xFFFFFFFF),
    snackBg = Color(0xFF15191E), snackInk = Color(0xFFFFFFFF),
    bgTop = Color(0xFFE4EAF0), bgBottom = Color(0xFFF6F8FA), inGreen = Color(0xFF0B6B4F), chip = Color(0xFFDFE7EE),
    field = Color(0xFFFFFFFF), handle = Color(0xFF9AA5AF), cardOutline = Color(0xFF7B8790), caret = Color(0xFF15191E),
)

val DarkColors = FlickColors(
    page = Color(0xFF0D1216), surface = Color(0xFF0D1216), sunk = Color(0xFF151C23), mutedBg = Color(0xFF263240),
    ink = Color(0xFFEEF2F5), ink2 = Color(0xFFA9B4BF), ink3 = Color(0xFF8A959E),
    line = Color(0xFF2A343E), lineStrong = Color(0xFF6B7782),
    accent = Color(0xFF0B6B4F), accentPress = Color(0xFF0E7A5A), accentText = Color(0xFF5CC59F), accentSoft = Color(0xFF143A2E),
    doneDot = Color(0xFF5CC59F), doneCheck = Color(0xFF151C23),
    danger = Color(0xFFFF9B8F), dangerSoft = Color(0xFF3B1A17), warn = Color(0xFFF0C46A), warnSoft = Color(0xFF33280F),
    skeleton = Color(0xFF263240), frame = Color(0xFF2A343E), raised = Color(0xFF1D252E),
    snackBg = Color(0xFF1D252E), snackInk = Color(0xFFEEF2F5),
    bgTop = Color(0xFF1F2A36), bgBottom = Color(0xFF0D1216), inGreen = Color(0xFF5CC59F), chip = Color(0xFF263240),
    field = Color(0xFF1D252E), handle = Color(0xFF4A5663), cardOutline = Color(0xFF6B7782), caret = Color(0xFFFFFFFF),
)

object TypeSizes {
    val group = 15.sp
    val meta = 15.sp
    val ui = 16.sp
    val body = 17.sp
    val title = 20.sp
    val screen = 24.sp
    val input = 32.sp
    val big = 40.sp
}

object Shapes {
    val input = 10.dp
    val chip = 10.dp
    val button = 12.dp
    val note = 12.dp
    val card = 16.dp
    val dialog = 20.dp
    val sheet = 24.dp
    val pill = 999.dp
    val gutter = 20.dp

    val rail = 32.dp

    val iconHang = 14.dp
    val cardInset = 20.dp
    val cardPad = 12.dp
    const val iconStroke = 1.6f
    val gradientHeight = 420.dp

    val homeAxis = 24.dp
    val homeCardInset = 12.dp
}

const val HOME_CARD_ALPHA = 0.10f

val FlickColors.homeCard: Color get() = ink2.copy(alpha = HOME_CARD_ALPHA)

val FlickColors.homeCardSolid: Color get() = homeCard.compositeOver(page)

val LocalFlickColors = staticCompositionLocalOf { DarkColors }

@Composable
fun FlickTheme(dark: Boolean = true, content: @Composable () -> Unit) {
    val c = if (dark) DarkColors else LightColors
    CompositionLocalProvider(
        LocalFlickColors provides c,
        LocalTextSelectionColors provides TextSelectionColors(handleColor = c.accentText, backgroundColor = c.accent.copy(alpha = 0.4f)),
        content = content,
    )
}
