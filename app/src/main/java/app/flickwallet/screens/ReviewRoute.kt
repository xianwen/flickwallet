package app.flickwallet.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.flickwallet.R
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

@Composable
internal fun ReviewRoute(from: String?, network: String, to: @Composable ColumnScope.() -> Unit) {
    val fromLabel = stringResource(R.string.label_from)
    val networkLabel = stringResource(R.string.label_network)
    Column(Modifier.fillMaxWidth().padding(start = Shapes.gutter).testTag(REVIEW_ROUTE)) {
        if (from != null) {
            RouteStep(RouteMark.FROM, lineAbove = false, lineBelow = true) {
                Column(Modifier.padding(end = Shapes.rail, bottom = 12.dp).semantics(mergeDescendants = true) {}) {
                    Txt(fromLabel, T.meta, colors.ink2)
                    Gap(2.dp)
                    Txt(from, T.title, colors.ink, maxLines = 2)
                }
            }
            Gap(CUT)
        }
        Txt(
            network, T.meta, colors.ink2,
            Modifier.padding(end = Shapes.rail).semantics { contentDescription = "$networkLabel, $network" },
        )
        Gap(CUT)
        RouteStep(RouteMark.TO, lineAbove = true, lineBelow = false) {
            Column(Modifier.padding(top = 12.dp), content = to)
        }
    }
}

internal const val REVIEW_ROUTE = "review-route"

private enum class RouteMark { FROM, TO }

private val CUT = 8.dp
private val MARK = 12.dp
private val LINE = 1.dp

private val TEXT_IN = 28.dp

private val MID_ABOVE_BASELINE = 5.dp

@Composable
private fun RouteStep(mark: RouteMark, lineAbove: Boolean, lineBelow: Boolean, content: @Composable () -> Unit) {
    val line = colors.line
    val dot = when (mark) {
        RouteMark.FROM -> Modifier.background(colors.accentText, CircleShape)
        RouteMark.TO -> Modifier.border(1.5.dp, colors.ink2, CircleShape)
    }
    Layout(
        contents = listOf(
            content,
            { Box(dot) },
            { if (lineAbove) Box(Modifier.background(line)) },
            { if (lineBelow) Box(Modifier.background(line)) },
        ),
    ) { (contents, marks, aboves, belows), constraints ->
        val textIn = TEXT_IN.roundToPx()
        val body = contents.first().measure(
            constraints.copy(minWidth = 0, minHeight = 0, maxWidth = (constraints.maxWidth - textIn).coerceAtLeast(0)),
        )
        val m = MARK.roundToPx()
        val base = body[FirstBaseline]
        val center = if (base == androidx.compose.ui.layout.AlignmentLine.Unspecified) body.height / 2
        else base - MID_ABOVE_BASELINE.roundToPx()
        val height = maxOf(body.height, center + m / 2)
        val markTop = (center - m / 2).coerceAtLeast(0)
        val lineW = LINE.roundToPx().coerceAtLeast(1)
        val lineX = m / 2 - lineW / 2
        val placedMark = marks.first().measure(Constraints.fixed(m, m))
        val above = aboves.firstOrNull()?.measure(Constraints.fixed(lineW, markTop.coerceAtLeast(0)))
        val belowTop = markTop + m
        val below = belows.firstOrNull()?.measure(Constraints.fixed(lineW, (height - belowTop).coerceAtLeast(0)))
        layout(constraints.maxWidth, height) {
            above?.place(lineX, 0)
            placedMark.place(0, markTop)
            below?.place(lineX, belowTop)
            body.place(textIn, 0)
        }
    }
}
