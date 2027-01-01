package app.flickwallet.screens

import app.flickwallet.R
import app.flickwallet.model.AppText
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import app.flickwallet.model.HistorySpinnerMemory
import app.flickwallet.model.HistoryText
import app.flickwallet.model.RowUi
import app.flickwallet.model.WalletVerdict
import app.flickwallet.ui.LoadingArc
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

import app.flickwallet.data.format.HomeFormat
import app.flickwallet.ui.Dir
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.LinkButton
object RecentTags {
    const val STATUS = "recent-status"
    const val SLOT = "recent-slot"
    const val HEADER = "recent-header"
}

@Composable
internal fun ColumnScope.RecentPanel(
    walletId: Long?,
    rows: List<RowUi>?,
    status: WalletVerdict?,
    active: Boolean,
    mem: HistorySpinnerMemory,
    onSeeAll: () -> Unit,
    onRow: (Long) -> Unit,
    onRetry: () -> Unit = {},
    fresh: Boolean = false,
    nowMs: Long = System.currentTimeMillis(),
) {
    val slot = HistoryText.mixedSlot(rows?.let { it.isNotEmpty() }, status?.chains)
    val spinner = spinnerShown(walletId, if (slot == HistoryText.Slot.BLANK) null else slot == HistoryText.Slot.LOADING, mem)
    val recent = HistoryText.recent(slot, spinner)
    val v = if (recent.slot == HistoryText.Slot.EMPTY && status?.of(app.flickwallet.core.ChainKind.BNB) != null)
        recent.copy(spoken = HistoryText.LIMITED) else recent
    SectionSlot(
        Modifier.fillMaxWidth().testTag(RecentTags.HEADER),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(AppText(R.string.recent_title), T.group, colors.ink2, Modifier.semantics { heading() })
                StatusNode(walletId, v.spoken, active, mem)
            }
        },
        action = { SeeAllButton(onSeeAll) },
    )
    HomeCard(HomeTags.RECENT_CARD) {
    if (fresh) {
        SlotLine { Txt("—", T.body, colors.ink3, Modifier.clearAndSetSemantics { contentDescription = AppText(R.string.recent_not_read) }) }
        return@HomeCard
    }
    when (v.slot) {
        HistoryText.Slot.NONE -> Unit
        HistoryText.Slot.BLANK -> SlotLine { Txt(" ", T.body, colors.ink2, Modifier.clearAndSetSemantics { }) }
        HistoryText.Slot.LOADING -> SlotLine(center = true) { LoadingArc() }
        HistoryText.Slot.EMPTY -> SlotLine { Txt(v.spoken, T.body, colors.ink2, Modifier.clearAndSetSemantics { }) }
        HistoryText.Slot.UNAVAILABLE -> SlotLine { UnavailableLine(onRetry, Modifier.clearAndSetSemantics { }, online = status?.online != false) }
    }
    val list = rows.orEmpty()
    val now = nowMs
    val zone = java.time.ZoneId.systemDefault()
    val shown = remember(list, now / 60_000, zone) { recentRows(list, now, zone, java.util.Locale.getDefault()) }
    val form = addressForm(
        shown, windowWidthDp() - (Shapes.homeCardInset * 2 + Shapes.cardPad * 2 + 52.dp), uiMemos().home,
    )
    shown.forEach { r -> ActivityRow(r, form) { onRow(r.id) } }
    }
}

internal fun recentRows(rows: List<RowUi>, nowMs: Long, zone: java.time.ZoneId, locale: java.util.Locale): List<RowUi> =
    rows.map { r ->
        val at = r.atMs
        if (at == null || r.time.isEmpty() || r.dir == Dir.PENDING) r
        else r.copy(time = HomeFormat.recentTime(at, nowMs, zone, locale, app.flickwallet.model.AppFormatWords.current))
    }

internal val SECTION_BASELINE_UP = 12.dp

internal val SECTION_SLOT = 44.dp

internal val RECENT_BASELINE_UP = SECTION_BASELINE_UP

internal val RECENT_SLOT = SECTION_SLOT

internal val SEE_ALL_END = 12.dp

@Composable
private fun SectionSlot(modifier: Modifier, title: @Composable () -> Unit, action: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(contents = listOf(title, action), modifier = modifier) { (ts, acts), cs ->
        val w = cs.maxWidth
        val gutter = Shapes.homeAxis.roundToPx()
        val end = SEE_ALL_END.roundToPx()
        val loose = cs.copy(minWidth = 0, minHeight = 0)
        val a = acts.first().measure(loose)
        val t = ts.first().measure(loose.copy(maxWidth = (w - gutter - end - a.width).coerceAtLeast(0)))
        fun base(p: androidx.compose.ui.layout.Placeable) =
            p[androidx.compose.ui.layout.FirstBaseline].takeIf { it != androidx.compose.ui.layout.AlignmentLine.Unspecified } ?: p.height
        val up = RECENT_BASELINE_UP.roundToPx()
        val h = maxOf(RECENT_SLOT.roundToPx(), base(t) + up)
        val line = h - up
        layout(w, h) {
            t.place(gutter, line - base(t))
            a.place(w - end - a.width, line - base(a))
        }
    }
}

@Composable
private fun SeeAllButton(onClick: () -> Unit) {
    Row(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(AppText(R.string.recent_see_all), T.meta.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), colors.ink2)
        Spacer(Modifier.width(4.dp))
        Icon(Icons.Chevron, colors.ink2, 18.dp)
    }
}

internal val SLOT_HEIGHT = 72.dp

@Composable
private fun SlotLine(center: Boolean = false, content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = SLOT_HEIGHT).testTag(RecentTags.SLOT).padding(horizontal = Shapes.cardPad, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = if (center) androidx.compose.foundation.layout.Arrangement.Center else androidx.compose.foundation.layout.Arrangement.Start,
    content = content,
)

@android.annotation.SuppressLint("ModifierParameter")
@Composable
internal fun RowScope.UnavailableLine(onRetry: () -> Unit, textModifier: Modifier = Modifier, online: Boolean = true) {
    Txt(HistoryText.UNAVAILABLE, T.body, colors.ink2, textModifier.weight(1f))
    if (online) {
        Spacer(Modifier.width(12.dp))
        LinkButton(HistoryText.TRY_AGAIN, onRetry)
    }
}

@Composable
private fun StatusNode(walletId: Long?, spoken: String, active: Boolean, mem: HistorySpinnerMemory) {
    val wasActive = remember(walletId) { BooleanArray(1) }
    val liveUntil = remember(walletId) { LongArray(1) }
    val last = walletId?.let { mem.lastAnnounced[it] }
    val window = liveUntil[0] > mem.now()
    val live = active && wasActive[0] && spoken.isNotEmpty() && (spoken != last || window)
    Box(
        Modifier.size(1.dp).testTag(RecentTags.STATUS).semantics {
            if (spoken.isNotEmpty()) text = AnnotatedString(spoken)
            if (live) liveRegion = LiveRegionMode.Polite
        },
    )
    SideEffect {
        wasActive[0] = active
        if (active && walletId != null && spoken.isNotEmpty() && spoken != mem.lastAnnounced[walletId]) {
            if (live) liveUntil[0] = mem.now() + HistorySpinnerMemory.LIVE_MS
            mem.lastAnnounced[walletId] = spoken
        }
    }
}

@Composable
private fun spinnerShown(walletId: Long?, pending: Boolean?, mem: HistorySpinnerMemory): Boolean {
    var shown by remember(walletId) { mutableStateOf(walletId != null && pending == true && mem.shownAt.containsKey(walletId)) }
    LaunchedEffect(walletId, pending) {
        val id = walletId ?: return@LaunchedEffect
        when (pending) {
            true -> if (!shown) {
                val now = mem.now()
                val since = mem.pendingSince.getOrPut(id) { now }
                delay((since + HistorySpinnerMemory.DELAY_MS - now).coerceAtLeast(0))
                mem.shownAt[id] = mem.now()
                shown = true
            }
            false -> {
                mem.pendingSince.remove(id)
                val at = mem.shownAt[id]
                if (shown && at != null) delay((at + HistorySpinnerMemory.HOLD_MS - mem.now()).coerceAtLeast(0))
                mem.shownAt.remove(id)
                shown = false
            }
            null -> Unit
        }
    }
    return shown
}
