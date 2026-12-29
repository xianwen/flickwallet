package app.flickwallet.screens

import app.flickwallet.R
import app.flickwallet.model.AppText
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.ui.fadeInOnChange
import app.flickwallet.model.spokenAmount

import app.flickwallet.model.RefreshStates
import app.flickwallet.model.StatusChip
object HeaderTags {
    const val HEADER = "home-header"
    const val BALANCE = "home-balance"
}

internal const val BALANCE_TOP = 11.5f
internal const val PINNED_UNDER = 20f
internal const val ASSETS_PULL = 5.5f
internal val WALLET_BAR_FADE = 24.dp
internal const val WRAP_BELOW_ROW = 41f

internal fun balanceRowDp(fontScale: Float): Float = maxOf(48f, 46f * fontScale)

internal fun pinnedBaseDp(fontScale: Float): Float = BALANCE_TOP + balanceRowDp(fontScale) + PINNED_UNDER

internal data class BalanceFit(val sizeDp: Float, val healthyDp: Float, val wrapped: Boolean)

internal fun balanceFit(widthAt: (Float) -> Float, rowDp: Float, statusDp: Float?, fontScale: Float, gapDp: Float = 12f): BalanceFit {
    val floor = maxOf(20f, 17f * fontScale)
    var size = 40f * fontScale
    while (widthAt(size) > rowDp && size - 0.5f >= floor) size -= 0.5f
    val healthy = size
    if (statusDp == null) return BalanceFit(healthy, healthy, false)
    val avail = rowDp - statusDp - gapDp
    val low = maxOf(floor, healthy * 0.75f)
    while (widthAt(size) > avail && size - 0.5f >= low) size -= 0.5f
    return if (widthAt(size) > avail) BalanceFit(healthy, healthy, true) else BalanceFit(size, healthy, false)
}

internal fun pageColorAt(top: Color, bottom: Color, yDp: Float): Color = lerp(top, bottom, (yDp / Shapes.gradientHeight.value).coerceIn(0f, 1f))

private fun balanceStyle(sizeDp: Float, fontScale: Float) =
    T.big.copy(fontSize = (sizeDp / fontScale).sp, lineHeight = 46.sp, letterSpacing = (-0.01).em)

@Composable
internal fun BalanceHeader(
    total: String?,
    label: String,
    fresh: Boolean,
    status: StatusChip?,
    onOpen: (() -> Unit)?,
    onRefresh: () -> Unit,
    announcer: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val fs = LocalConfiguration.current.fontScale
    val measurer = rememberTextMeasurer()
    val statusStyle = T.uiRegular
    val statusDp = status?.let { s ->
        remember(s.words, s.arc, fs, density) {
            with(density) { measurer.measure(s.words, statusStyle).size.width.toDp().value } + (if (s.arc) 14f else 8f * fs) + 8f
        }
    }
    val shown = when { fresh -> "—"; else -> total }
    BoxWithConstraints(modifier.fillMaxWidth().testTag(HeaderTags.HEADER)) {
        val row = maxWidth.value - 2 * Shapes.homeAxis.value
        val ref = 40f * fs
        val refWidth = remember(shown, fs, density) {
            shown?.let { with(density) { measurer.measure(it, balanceStyle(ref, fs)).size.width.toDp().value } }
        }
        val fit = if (refWidth == null) BalanceFit(ref, ref, false) else balanceFit({ refWidth * it / ref }, row, statusDp, fs)
        val rowDp = balanceRowDp(fs)
        val base = pinnedBaseDp(fs)
        val wrapCentre = BALANCE_TOP + rowDp + WRAP_BELOW_ROW
        val wrapped = status != null && fit.wrapped
        Layout(
            contents = listOf(
                { BalanceText(shown, fresh, fit.sizeDp, label, fs, onOpen, onRefresh) },
                { if (status != null) StatusChipView(status, onOpen) },
                announcer,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) { (bs, sts, ans), cs ->
            val w = cs.maxWidth
            val gutter = Shapes.homeAxis.roundToPx()
            val loose = cs.copy(minWidth = 0, minHeight = 0)
            val top = BALANCE_TOP.dp.roundToPx()
            val rowH = rowDp.dp.roundToPx()
            val b = bs.first().measure(loose.copy(maxWidth = (w - 2 * gutter).coerceAtLeast(0)))
            val st = sts.firstOrNull()?.measure(loose.copy(maxWidth = (w - 2 * gutter).coerceAtLeast(0)))
            val an = ans.firstOrNull()?.measure(loose)
            val h = maxOf(base.dp.roundToPx(), if (st != null && wrapped) (wrapCentre.dp.toPx() + st.height / 2f).toInt() else 0)
            layout(w, h) {
                b.place(gutter, top + (rowH - b.height) / 2)
                if (st != null) {
                    val y = if (wrapped) (wrapCentre.dp.toPx() - st.height / 2f).toInt() else top + (rowH - st.height) / 2
                    st.place(w - gutter - st.width, y)
                }
                an?.place(gutter, top)
            }
        }
    }
}

@Composable
private fun BalanceText(shown: String?, fresh: Boolean, sizeDp: Float, label: String, fs: Float, onOpen: (() -> Unit)?, onRefresh: () -> Unit) {
    if (shown == null) {
        Box(Modifier.width(220.dp).height(40.dp).clip(RoundedCornerShape(8.dp)).background(colors.skeleton).testTag(HeaderTags.BALANCE))
        return
    }
    val size by animateFloatAsState(sizeDp, tween(200), label = "balance-size")
    val refresh = listOf(CustomAccessibilityAction(RefreshStates.REFRESH) { onRefresh(); true })
    val said = if (fresh) AppText(R.string.header_not_read, label) else "$label ${spokenAmount(shown)}"
    Txt(
        shown, balanceStyle(size, fs), if (fresh) colors.ink3 else colors.ink,
        Modifier.testTag(HeaderTags.BALANCE)
            .then(if (onOpen == null) Modifier else Modifier.clickable(onClickLabel = AppText(R.string.status_title), onClick = onOpen))
            .clearAndSetSemantics {
                contentDescription = said
                if (onOpen != null) {
                    customActions = refresh
                    onClick(label = AppText(R.string.status_title)) { onOpen(); true }
                }
            }
            .then(if (fresh) Modifier else Modifier.fadeInOnChange(shown)),
        maxLines = 1,
    )
}
