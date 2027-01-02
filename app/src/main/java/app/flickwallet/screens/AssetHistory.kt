package app.flickwallet.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.flickwallet.model.ActivityItem
import app.flickwallet.model.HistoryText
import app.flickwallet.model.RowUi
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.LocalInCard
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.ui.homeCard

internal object AssetCards {
    sealed interface Piece {
        val key: Any
    }

    data class Day(override val key: Any, val label: String, val said: String?, val first: Boolean) : Piece

    data class Row(val item: ActivityItem, val top: Boolean, val bottom: Boolean) : Piece {
        override val key: Any get() = item.key
    }

    fun pieces(items: List<ActivityItem>): List<Piece> {
        val out = ArrayList<Piece>(items.size)
        var days = 0
        items.forEachIndexed { i, it ->
            if (it is ActivityItem.Header) {
                out += Day(it.key, it.label, it.said, first = days++ == 0)
            } else {
                val prev = items.getOrNull(i - 1)
                val next = items.getOrNull(i + 1)
                out += Row(it, top = prev == null || prev is ActivityItem.Header, bottom = next == null || next is ActivityItem.Header)
            }
        }
        return out
    }

    fun filterShown(networks: Int, chosen: Boolean, anyHistory: Boolean): Boolean =
        networks > 1 && (chosen || anyHistory)
}

object AssetHistoryTags {
    const val DAY = "asset-day"
    const val CARD = "asset-day-card"
    const val HEADING = "asset-activities-heading"
}

internal val DAY_BASELINE_UP = SECTION_BASELINE_UP

internal val LIST_FIRST_DATE_BASELINE = 20.dp
internal val LIST_DATE_BASELINE = 23.dp
internal val LIST_DATE_BELOW = 7.dp
private val LIST_DATE_LEAD = 4.dp

internal val QUIET_DATE: TextStyle = T.meta.copy(fontSize = 14.sp, fontWeight = FontWeight.Normal, lineHeight = 14.sp * 1.35f)

internal val FIRST_DAY_SLOT = SECTION_SLOT

internal val DAY_SLOT = 40.dp

private val FILTER_END = 12.dp

fun LazyListScope.assetActivityItems(
    items: List<ActivityItem>,
    expanded: Set<String>,
    onToggle: (String) -> Unit,
    filter: (@Composable () -> Unit)?,
    heading: String? = null,
    quietDates: Boolean = false,
    onRow: (Long) -> Unit,
) {
    if (heading != null) return oneList(items, expanded, onToggle, filter, heading, quietDates, onRow)
    for (p in AssetCards.pieces(items)) {
        when (p) {
            is AssetCards.Day -> item(key = p.key, contentType = "day") {
                DaySlot(
                    if (p.first) FIRST_DAY_SLOT else DAY_SLOT,
                    Modifier.then(if (p.first && filter != null) Modifier.zIndex(1f) else Modifier),
                    title = { DayLabel(RowUi.groupLabel(p.label), p.said) },
                    action = if (p.first) filter else null,
                )
            }
            is AssetCards.Row -> when (val it = p.item) {
                is ActivityItem.Tx -> item(key = p.key, contentType = "tx") {
                    CardRow(p.top, p.bottom) { ActivityRow(it.row) { onRow(it.row.id) } }
                }
                is ActivityItem.HiddenLine -> item(key = p.key, contentType = "hidden") {
                    CardRow(p.top, p.bottom) { HiddenLine(it.count, it.key in expanded) { onToggle(it.key) } }
                }
                is ActivityItem.Header -> Unit
            }
        }
    }
}

internal const val HEADING_KEY = "activities"

private fun LazyListScope.oneList(
    items: List<ActivityItem>,
    expanded: Set<String>,
    onToggle: (String) -> Unit,
    filter: (@Composable () -> Unit)?,
    title: String,
    quietDates: Boolean,
    onRow: (Long) -> Unit,
) {
    val pieces = AssetCards.pieces(items)
    if (pieces.isEmpty()) return
    item(key = HEADING_KEY, contentType = "day") {
        DaySlot(
            FIRST_DAY_SLOT,
            Modifier.then(if (filter != null) Modifier.zIndex(1f) else Modifier),
            title = { Txt(title, T.ui, colors.ink, Modifier.testTag(AssetHistoryTags.HEADING).semantics { heading() }, maxLines = 1) },
            action = filter,
        )
    }
    pieces.forEachIndexed { i, p ->
        val top = i == 0
        val bottom = i == pieces.lastIndex
        when (p) {
            is AssetCards.Day -> item(key = p.key, contentType = "list-day") {
                CardRow(top, bottom) { ListDate(RowUi.groupLabel(p.label), p.said, top, quietDates) }
            }
            is AssetCards.Row -> when (val it = p.item) {
                is ActivityItem.Tx -> item(key = p.key, contentType = "tx") {
                    CardRow(top, bottom) { ActivityRow(it.row) { onRow(it.row.id) } }
                }
                is ActivityItem.HiddenLine -> item(key = p.key, contentType = "hidden") {
                    CardRow(top, bottom) { HiddenLine(it.count, it.key in expanded) { onToggle(it.key) } }
                }
                is ActivityItem.Header -> Unit
            }
        }
    }
}

@Composable
private fun ListDate(text: String, said: String?, first: Boolean, quiet: Boolean = false) {
    val up = if (first) LIST_FIRST_DATE_BASELINE else LIST_DATE_BASELINE
    Layout(content = { DayLabel(text, said, if (quiet) QUIET_DATE else T.group) }, modifier = Modifier.fillMaxWidth().padding(horizontal = Shapes.cardPad)) { ms, cs ->
        val t = ms.first().measure(cs.copy(minWidth = 0, minHeight = 0))
        val base = t[FirstBaseline].takeIf { it != AlignmentLine.Unspecified } ?: t.height
        val line = maxOf(up.roundToPx(), base - LIST_DATE_LEAD.roundToPx())
        val h = line + maxOf(LIST_DATE_BELOW.roundToPx(), t.height - base)
        layout(cs.maxWidth, h) { t.place(0, line - base) }
    }
}

@Composable
internal fun CardRow(top: Boolean, bottom: Boolean, content: @Composable () -> Unit) {
    val r = Shapes.card
    val shape = RoundedCornerShape(topStart = if (top) r else 0.dp, topEnd = if (top) r else 0.dp, bottomStart = if (bottom) r else 0.dp, bottomEnd = if (bottom) r else 0.dp)
    CompositionLocalProvider(LocalInCard provides true) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Shapes.homeCardInset).testTag(AssetHistoryTags.CARD)
                .clip(shape).background(colors.homeCard)
                .padding(top = if (top) HOME_CARD_PAD_V else 0.dp, bottom = if (bottom) HOME_CARD_PAD_V else 0.dp),
        ) { content() }
    }
}

@Composable
private fun DayLabel(text: String, said: String?, style: TextStyle = T.group) {
    val a11y = if (said == null) Modifier.semantics { heading() } else Modifier.clearAndSetSemantics { heading(); contentDescription = said }
    Txt(text, style, colors.ink2, Modifier.testTag(AssetHistoryTags.DAY).then(a11y), maxLines = 1)
}

@Composable
internal fun DaySlot(height: Dp, modifier: Modifier = Modifier, title: @Composable () -> Unit, action: (@Composable () -> Unit)?) {
    val end: @Composable () -> Unit = action ?: {}
    Layout(contents = listOf(title, end), modifier = modifier.fillMaxWidth()) { (ts, acts), cs ->
        val w = cs.maxWidth
        val axis = Shapes.homeAxis.roundToPx()
        val inset = FILTER_END.roundToPx()
        val loose = cs.copy(minWidth = 0, minHeight = 0)
        val a = acts.firstOrNull()?.measure(loose)
        val t = ts.firstOrNull()?.measure(loose.copy(maxWidth = (w - axis - (if (a != null) inset + a.width else axis)).coerceAtLeast(0)))
        fun base(p: Placeable) = p[FirstBaseline].takeIf { it != AlignmentLine.Unspecified } ?: p.height
        val up = DAY_BASELINE_UP.roundToPx()
        val h = maxOf(height.roundToPx(), (t?.let(::base) ?: 0) + up)
        val line = h - up
        layout(w, h) {
            t?.place(axis, line - base(t))
            a?.place(w - inset - a.width, line - base(a))
        }
    }
}

@Composable
internal fun NetworkFilterButton(label: String, said: String, on: Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onOpen)
            .clearAndSetSemantics {
                contentDescription = said
                role = Role.Button
                if (on) stateDescription = ActivityFilterText.FILTER_ON
                onClick { onOpen(); true }
            }
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(label, T.meta.copy(fontWeight = FontWeight.Medium), colors.ink2, maxLines = 1)
        Spacer(Modifier.width(4.dp))
        Icon(Icons.ChevronDown, colors.ink2, 18.dp)
    }
}

@Composable
internal fun HistoryPlaceholderCard() {
    CardRow(top = true, bottom = true) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp - HOME_CARD_PAD_V * 2).testTag(ActivityTags.STATE)
                .clearAndSetSemantics { contentDescription = HistoryText.LOADING }
                .padding(horizontal = Shapes.cardPad, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val c = colors.skeleton
            Box(Modifier.size(40.dp).clip(CircleShape).background(c))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Box(Modifier.width(112.dp).height(14.dp).clip(RoundedCornerShape(4.dp)).background(c))
                Spacer(Modifier.height(8.dp))
                Box(Modifier.width(80.dp).height(12.dp).clip(RoundedCornerShape(4.dp)).background(c))
            }
            Box(Modifier.width(72.dp).height(14.dp).clip(RoundedCornerShape(4.dp)).background(c))
        }
    }
}
