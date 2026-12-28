package app.flickwallet.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import app.flickwallet.BuildConfig
import app.flickwallet.Clipboard
import app.flickwallet.R
import app.flickwallet.ui.Plex
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import kotlinx.coroutines.delay

object VersionInfo {
    const val NAME = "Flick Wallet"
    const val LICENSE = "GPL-3.0"
    const val GITHUB = "https://github.com/xianwen/flickwallet"
    const val SITE = "https://flickwallet.app"
    const val COPIED_MS = 1800L

    fun line(name: String = BuildConfig.VERSION_NAME, code: Int = BuildConfig.VERSION_CODE): String = "$name ($code)"
}

object VersionTags {
    const val DIALOG = "version-dialog"
    const val COPY = "version-copy"
    const val COPY_ICON = "version-copy-icon"
    const val COPIED_ICON = "version-copied-icon"
    const val GITHUB = "version-github"
    const val SITE = "version-site"
}

private val DialogSurface = Color(0xFF141B1E)
private val Rim = Color(0x13FFFFFF)
private val Hairline = Color(0xFF293234)
private val Brand = Color(0xFF2AFB9E)
private val DialogShape = RoundedCornerShape(23.dp)

private val TitleStyle = TextStyle(fontFamily = Plex, fontSize = 25.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.55).sp)
private val VersionStyle = TextStyle(fontFamily = Plex, fontSize = 17.sp, fontFeatureSettings = "tnum")
private val LicenseStyle = TextStyle(fontFamily = Plex, fontSize = 15.sp)
private val LinkStyle = TextStyle(fontFamily = Plex, fontSize = 16.sp, fontWeight = FontWeight.Medium)

@Composable
internal fun VersionDialog(onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        androidx.compose.runtime.SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { w ->
                w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                @Suppress("DEPRECATION")
                w.navigationBarColor = android.graphics.Color.TRANSPARENT
                w.isNavigationBarContrastEnforced = false
            }
        }
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.65f))
                .pointerInput(Unit) { detectTapGestures { onDismiss() } }
                .safeDrawingPadding(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.padding(24.dp).widthIn(max = 332.dp).fillMaxWidth()
                    .shadow(24.dp, DialogShape, ambientColor = Color.Black, spotColor = Color.Black)
                    .clip(DialogShape).background(DialogSurface).border(0.75.dp, Rim, DialogShape)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .semantics { paneTitle = VersionInfo.NAME; dialog() }
                    .testTag(VersionTags.DIALOG)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Orbit()
                Spacer(Modifier.height(7.dp))
                Txt(VersionInfo.NAME, TitleStyle, colors.ink)
                CopyLine(VersionInfo.line())
                Txt(VersionInfo.LICENSE, LicenseStyle, colors.ink2)
                Spacer(Modifier.height(20.dp))
                Box(Modifier.padding(horizontal = 28.dp).fillMaxWidth().height(0.8.dp).background(Hairline))
                Spacer(Modifier.height(3.dp))
                Links()
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun Orbit() {
    Box(Modifier.fillMaxWidth().height(116.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val glow = Offset(size.width / 2, 66.dp.toPx())
            val r = 111.dp.toPx()
            drawCircle(Brush.radialGradient(listOf(Brand.copy(alpha = 0.095f), Brand.copy(alpha = 0f)), glow, r), r, glow)
            val c = Offset(size.width / 2, 67.dp.toPx())
            val inner = 41.dp.toPx()
            for (i in 0 until 60) {
                val major = i % 5 == 0
                val a = Math.toRadians(i * 6.0)
                val dx = kotlin.math.sin(a).toFloat()
                val dy = -kotlin.math.cos(a).toFloat()
                val outer = (if (major) 49 else 45).dp.toPx()
                drawLine(
                    if (major) MintTickMajor else MintTickMinor,
                    Offset(c.x + dx * inner, c.y + dy * inner), Offset(c.x + dx * outer, c.y + dy * outer),
                    (if (major) 1.15f else 0.95f).dp.toPx(), StrokeCap.Butt,
                )
            }
        }
        Image(
            painterResource(R.drawable.ic_mark), contentDescription = null, contentScale = ContentScale.Fit,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 47.dp, start = 5.17.dp).size(43.17.dp, 42.dp),
        )
    }
}

private val MintTickMajor = Color(0x945CC59F)
private val MintTickMinor = Color(0x505CC59F)

@Composable
private fun CopyLine(text: String) {
    val context = LocalContext.current
    var copies by remember { mutableIntStateOf(0) }
    LaunchedEffect(copies) {
        if (copies > 0) {
            delay(VersionInfo.COPIED_MS)
            copies = 0
        }
    }
    val copied = copies > 0
    Box(
        Modifier.padding(horizontal = 24.dp).fillMaxWidth()
            .layout { m, c ->
                val p = m.measure(c)
                val bleed = 5.dp.roundToPx()
                layout(p.width, (p.height - 2 * bleed).coerceAtLeast(0)) { p.place(0, -bleed) }
            }
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = "Copy") {
                Clipboard.copyText(context, "Flick Wallet version", text)
                copies++
            }
            .semantics { if (copied) stateDescription = "Copied" }
            .testTag(VersionTags.COPY),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(text, VersionStyle, colors.ink, Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(9.dp))
            Image(
                if (copied) CheckGlyph else CopyGlyph, contentDescription = null,
                colorFilter = ColorFilter.tint(if (copied) Brand else colors.accentText),
                modifier = Modifier.size(18.dp).testTag(if (copied) VersionTags.COPIED_ICON else VersionTags.COPY_ICON),
            )
        }
    }
}

@Composable
private fun Links() {
    val context = LocalContext.current
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        Link("GitHub", GithubGlyph, VersionTags.GITHUB) { openLink(context, VersionInfo.GITHUB) }
        Link("flickwallet.app", WebGlyph, VersionTags.SITE) { openLink(context, VersionInfo.SITE) }
    }
}

@Composable
private fun Link(label: String, icon: ImageVector, tag: String, onClick: () -> Unit) {
    Row(
        Modifier.heightIn(min = 60.dp).clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Open", onClick = onClick)
            .testTag(tag).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(icon, contentDescription = null, colorFilter = ColorFilter.tint(colors.accentText), modifier = Modifier.size(21.dp))
        Spacer(Modifier.width(7.dp))
        Txt(label, LinkStyle, colors.accentText)
    }
}

private fun openLink(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        Clipboard.copyText(context, VersionInfo.NAME, url)
    }
}

private fun glyph(name: String, width: Float, vararg paths: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
    paths.forEach { d ->
        addPath(
            PathParser().parsePathString(d).toNodes(),
            stroke = SolidColor(Color.Black), strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        )
    }
}.build()

private val CopyGlyph = glyph(
    "version-copy", 1.8f,
    "M10.75 8.4 H18.65 A2.35 2.35 0 0 1 21 10.75 V19.05 A2.35 2.35 0 0 1 18.65 21.4 H10.75 A2.35 2.35 0 0 1 8.4 19.05 V10.75 A2.35 2.35 0 0 1 10.75 8.4 Z",
    "M5.1 15.5 Q2.9 15.5 2.9 13.2 L2.9 5 Q2.9 2.65 5.3 2.65 L13.4 2.65 Q15.65 2.65 15.65 5.1",
)
private val CheckGlyph = glyph("version-check", 2.5f, "M3.8 12.4 L9.4 17.7 L20.6 6.4")
private val WebGlyph = glyph(
    "version-web", 1.8f,
    "M21.6 12 A9.6 9.6 0 1 1 2.4 12 A9.6 9.6 0 1 1 21.6 12 Z",
    "M16.25 12 A4.25 9.6 0 1 1 7.75 12 A4.25 9.6 0 1 1 16.25 12 Z",
    "M2.4 12 H21.6",
)
private val GithubGlyph = ImageVector.Builder("version-github", 24.dp, 24.dp, 24f, 24f).apply {
    addPath(
        PathParser().parsePathString(
            "M12 1 C5.92 1 1 5.92 1 12 C1 16.86 4.15 20.99 8.52 22.45 C9.07 22.55 9.27 22.21 9.27 21.92 L9.25 19.85 " +
                "C6.19 20.52 5.55 18.55 5.55 18.55 C5.05 17.28 4.33 16.94 4.33 16.94 C3.33 16.26 4.4 16.27 4.4 16.27 " +
                "C5.51 16.35 6.09 17.41 6.09 17.41 C7.07 19.09 8.67 18.6 9.3 18.32 Q9.43 17.25 10 16.85 " +
                "C7.55 16.57 4.98 15.63 4.98 11.41 Q4.98 9.56 6.11 8.46 Q5.57 7.01 6.22 5.55 Q7.2 5.26 9.25 6.67 " +
                "Q12 5.95 14.75 6.67 Q16.79 5.26 17.78 5.55 Q18.43 7.01 17.89 8.46 Q19.02 9.56 19.02 11.41 " +
                "C19.02 15.64 16.44 16.56 14 16.83 Q14.77 17.51 14.77 18.98 L14.75 21.92 Q14.75 22.55 15.48 22.45 " +
                "C19.85 20.99 23 16.86 23 12 C23 5.92 18.08 1 12 1 Z",
        ).toNodes(),
        fill = SolidColor(Color.Black),
    )
}.build()
