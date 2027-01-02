package app.flickwallet.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.core.ChainKind
import app.flickwallet.R
import app.flickwallet.model.AppModel
import app.flickwallet.model.AppText
import app.flickwallet.model.ChipHold
import app.flickwallet.model.ChipPlace
import app.flickwallet.model.StatusChip
import app.flickwallet.model.StatusChips
import app.flickwallet.model.StatusSheet
import app.flickwallet.model.WalletVerdict
import app.flickwallet.ui.Divider
import app.flickwallet.ui.Gap
import app.flickwallet.ui.LoadingArc
import app.flickwallet.ui.LocalClock
import app.flickwallet.ui.SecondaryButton
import app.flickwallet.ui.Section
import app.flickwallet.ui.Sheet
import app.flickwallet.ui.SnackSlot
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

import app.flickwallet.LocalPull
import app.flickwallet.model.OpenSend
import app.flickwallet.model.RefreshStates
import app.flickwallet.model.SendText
import app.flickwallet.ui.Snack
internal const val CHIP_TICK_MS = 5_000L

@Composable
internal fun rememberTickingNow(): Long {
    val clock = LocalClock.current
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(CHIP_TICK_MS); tick++ } }
    @Suppress("UNUSED_EXPRESSION") tick
    return clock()
}

@Composable
internal fun rememberHeldChip(chip: StatusChip?, walletId: Long? = null): StatusChip? {
    val clock = LocalClock.current
    val hold = remember(walletId) { ChipHold() }
    var wake by remember { mutableLongStateOf(0L) }
    @Suppress("UNUSED_EXPRESSION") wake
    val shown = hold.next(chip, clock())
    val release = hold.releaseAtMs()
    LaunchedEffect(release, chip) {
        if (release != null && chip?.arc != true) {
            kotlinx.coroutines.delay((release - clock()).coerceAtLeast(0))
            wake++
        }
    }
    return shown
}

@Composable
internal fun rememberScreenChip(
    model: AppModel,
    scope: Collection<ChainKind>?,
    place: ChipPlace = ChipPlace.WALLET,
    sendChain: ChainKind? = null,
): Pair<WalletVerdict?, StatusChip?> {
    val status by model.walletStatus.collectAsStateWithLifecycle()
    val chip = StatusChips.chip(status, scope, place, sendChain)
    return status to rememberHeldChip(chip, status?.walletId)
}

internal const val STATUS_CHIP = STATUS_LINE

@Composable
fun StatusChipView(chip: StatusChip, onOpen: (() -> Unit)?, modifier: Modifier = Modifier) {
    Box(
        modifier.heightIn(min = 48.dp).testTag(STATUS_CHIP)
            .then(if (onOpen == null) Modifier else Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = AppText(R.string.status_title), role = Role.Button, onClick = onOpen))
            .clearAndSetSemantics {
                contentDescription = chip.spoken
                if (onOpen != null) {
                    role = Role.Button
                    onClick(label = AppText(R.string.status_title)) { onOpen(); true }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ChipMark(chip, dot = with(LocalDensity.current) { 8.sp.toDp() }, arc = 14.dp, stroke = 1.5.dp)
            Spacer(Modifier.width(8.dp))
            Txt(chip.words, T.uiRegular, colors.ink2, maxLines = 1)
        }
    }
}

@Composable
private fun ChipMark(chip: StatusChip, dot: Dp, arc: Dp, stroke: Dp) {
    val c = colors
    when {
        chip.arc -> Box(Modifier.testTag(CHIP_ARC)) { LoadingArc(boxSize = arc, stroke = stroke) }
        chip.mark != null -> Box(
            Modifier.offset(y = 1.dp).size(dot).clip(CircleShape)
                .background(if (chip.mark == StatusChip.Mark.OFFLINE) c.danger else c.warn)
                .testTag(if (chip.mark == StatusChip.Mark.OFFLINE) CHIP_DOT_OFFLINE else CHIP_DOT_NETWORKS),
        )
    }
}

internal const val CHIP_DOT_OFFLINE = "chip-dot-offline"

internal const val CHIP_ARC = "chip-arc"
internal const val CHIP_DOT_NETWORKS = "chip-dot-networks"

@Composable
private fun RowDot(mark: StatusChip.Mark) {
    Box(Modifier.size(8.dp).clip(CircleShape).background(if (mark == StatusChip.Mark.OFFLINE) colors.danger else colors.warn))
}

object StatusSheetTags {
    const val ROW = "status-sheet-row"
}

@Composable
fun StatusSheetView(sheet: StatusSheet, onClose: () -> Unit, onServers: (() -> Unit)?, onRefresh: () -> Unit) {
    Sheet(sheet.title, onClose, titleContent = {
        sheet.chip?.let { ChipMark(it, dot = 10.dp, arc = 16.dp, stroke = 1.5.dp); Spacer(Modifier.width(12.dp)) }
        Txt(sheet.title, T.title.copy(fontSize = 20.sp, fontWeight = FontWeight.Medium, lineHeight = 27.sp), colors.ink, Modifier.weight(1f).semantics { heading() }, maxLines = 2)
    }) {
        Section {
            if (sheet.chip != null) {
                Gap(8.dp)
                Txt(StatusChips.CHECKED, T.group, colors.ink2, Modifier.semantics { heading() })
            }
            sheet.rows.forEachIndexed { i, r ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(StatusSheetTags.ROW)
                        .clearAndSetSemantics { contentDescription = r.name + ", " + (if (r.time == "—") AppText(R.string.status_not_read) else r.time) + (if (r.dot != null) ", " + AppText(R.string.status_row_offline) else "") },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Txt(r.name, T.body, colors.ink2, Modifier.weight(1f))
                    r.dot?.let { RowDot(it); Spacer(Modifier.width(8.dp)) }
                    Txt(r.time, T.body, colors.ink)
                }
                if (i < sheet.rows.lastIndex) Divider(0.dp)
            }
            Gap(16.dp)
            val refresh: @Composable (Modifier) -> Unit = { m ->
                SecondaryButton(StatusChips.REFRESH, onRefresh, m, enabled = !sheet.refreshing)
            }
            if (onServers == null) {
                refresh(Modifier.fillMaxWidth())
            } else if (LocalConfiguration.current.fontScale >= 1.3f) {
                SecondaryButton(StatusChips.SERVERS, onServers, Modifier.fillMaxWidth())
                Gap(8.dp)
                refresh(Modifier.fillMaxWidth())
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SecondaryButton(StatusChips.SERVERS, onServers, Modifier.weight(1f))
                    refresh(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
internal fun ScreenStatusSheet(
    model: AppModel,
    scope: Collection<ChainKind>?,
    chip: StatusChip?,
    fromSend: Boolean,
    onClose: () -> Unit,
    onServers: () -> Unit,
    onRefresh: () -> Unit,
) {
    val status by model.walletStatus.collectAsStateWithLifecycle()
    val s = status ?: return
    val now = rememberTickingNow()
    val sheet = StatusSheet.of(s, scope, chip, now, fromSend)
    StatusSheetView(sheet, onClose, if (sheet.servers) onServers else null, onRefresh)
}

@Composable
internal fun SendChipAnnouncer(chip: StatusChip?, chain: ChainKind?) {
    var seq by remember { mutableLongStateOf(0L) }
    var text by remember { mutableStateOf("") }
    val last = remember { arrayOf<Any?>(Unit, Unit) }
    val words = chip?.words
    LaunchedEffect(words, chain) {
        val same = last[1] == chain && last[0] != Unit
        val changed = last[0] != words
        last[0] = words; last[1] = chain
        if (!same || !changed) return@LaunchedEffect
        val said = if (chain == null) words else StatusChips.sendAnnouncement(chip, chain)
        if (said == null) return@LaunchedEffect
        seq++
        text = said
    }
    val end = if (seq == 0L) null else RefreshStates.End(-1, true, seq)
    RefreshAnnouncer(end, { text })
}

internal class SendStatusUi(
    val chip: StatusChip?,
    val chipView: (@Composable () -> Unit)?,
    val unavailable: String?,
    val blocked: () -> Unit,
    val retry: () -> Unit,
    val bottom: @Composable () -> Unit,
)

@Composable
internal fun rememberSendStatus(
    model: AppModel,
    chain: ChainKind?,
    onRefresh: () -> Unit = {},
    onSheetClosed: () -> Unit = {},
    shown: Boolean = true,
    read: OpenSend? = null,
): SendStatusUi {
    val pull = LocalPull.current
    val scope = chain?.let { setOf(it) }
    val place = if (chain == null) ChipPlace.SEND_PICKER else ChipPlace.SEND
    val (_, raw) = rememberScreenChip(model, scope, place, chain)
    val chip = raw?.takeIf { shown }
    val unavailable = chip?.words ?: SendText.NO_FEE.takeIf { shown && read?.readFailed == true }
    var open by remember { mutableStateOf(false) }
    var snack by remember { mutableStateOf<Pair<String, Int>?>(null) }
    LaunchedEffect(snack) { if (snack != null) { kotlinx.coroutines.delay(4_000); snack = null } }
    if (open) ScreenStatusSheet(
        model, scope, chip, fromSend = true,
        onClose = { open = false; onSheetClosed() },
        onServers = {},
        onRefresh = { pull(); onRefresh() },
    )
    return SendStatusUi(
        chip = chip,
        chipView = chip?.let { c -> { StatusChipView(c, { open = true }) } },
        unavailable = unavailable,
        blocked = { unavailable?.let { snack = it to ((snack?.second ?: 0) + 1) } },
        retry = { pull(); onRefresh() },
        bottom = {
            SnackSlot(snack) { (text, _) ->
                Column {
                    Snack(text, Modifier.fillMaxWidth().testTag(SEND_STATUS_SNACK))
                    Gap(8.dp)
                }
            }
            SendChipAnnouncer(chip, chain)
        },
    )
}

internal const val SEND_STATUS_SNACK = "send-status-snack"

@Composable
internal fun ScreenRefreshAnnouncer(model: AppModel, scope: Collection<ChainKind>?) {
    val end by model.refreshEnds.collectAsStateWithLifecycle()
    val status by model.walletStatus.collectAsStateWithLifecycle()
    RefreshAnnouncer(end?.takeIf { it.walletId == status?.walletId }, {
        RefreshStates.announcement(StatusChips.chip(status, scope)?.takeIf { !it.arc }?.spoken)
    })
}
