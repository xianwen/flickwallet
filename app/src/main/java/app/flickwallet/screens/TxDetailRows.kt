package app.flickwallet.screens

import app.flickwallet.R
import app.flickwallet.model.AppText
import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.HorizontalAlignmentLine
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.flickwallet.data.format.Explorer
import app.flickwallet.model.AppModel
import app.flickwallet.model.TxDetailText
import app.flickwallet.nav.Nav
import app.flickwallet.ui.AddressBlock
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.OwnWalletPill
import app.flickwallet.ui.Section
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.address
import app.flickwallet.ui.colors

import app.flickwallet.core.ChainKind
import app.flickwallet.model.StatusChips
import app.flickwallet.ui.Snack
object TxDetailTags {
    const val SHORT_ADDRESS = "txd-short-address"
    const val FULL_ADDRESS = "txd-full-address"
    const val TX_SHORT = "txd-tx-short"
    const val TX_GRID = "txd-tx-grid"
}

private val CopyCentre = HorizontalAlignmentLine(::minOf)

private fun Modifier.copyCentre(at: (height: Int) -> Int) = layout { m, c ->
    val p = m.measure(c)
    layout(p.width, p.height, mapOf(CopyCentre to at(p.height))) { p.place(0, 0) }
}

@Composable
private fun TextStyle.upTo(max: Float): TextStyle {
    val scale = LocalDensity.current.fontScale
    return if (scale <= max) this else copy(fontSize = fontSize * (max / scale), lineHeight = lineHeight * (max / scale))
}

private val TextInset = 12.dp

private val ChevronSize = 24.dp

@Composable
fun RecipientRow(
    label: String,
    address: String,
    ownName: String?,
    chain: ChainKind,
    activity: Activity?,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val says = TxDetailText.recipient(label, ownName, address, expanded)
    val action = TxDetailText.addressAction(expanded)
    val stack = LocalConfiguration.current.fontScale >= 1.5f
    val valueStyle = valueStyle()
    val lineHeightDp = with(LocalDensity.current) { valueStyle.lineHeight.toDp() }
    Layout(
        contents = listOf(
            {
                Column(
                    Modifier.fillMaxWidth()
                        .clearAndSetSemantics {
                            contentDescription = says
                            role = Role.Button
                            stateDescription = TxDetailText.state(expanded)
                            onClick(label = action) { onToggle(); true }
                        }
                        .clickable(onClick = onToggle),
                ) {
                    Row(Modifier.heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                        Txt(label, T.meta, colors.ink2, maxLines = 1)
                        if (ownName != null) {
                            Spacer(Modifier.width(12.dp))
                            OwnWalletPill(ownName, Modifier.weight(1f, fill = false), spoken = null, outline = true)
                        }
                    }
                    Gap(4.dp)
                    Row(Modifier.fillMaxWidth().padding(start = TextInset, top = 8.dp, bottom = 8.dp)) {
                        Box(Modifier.weight(1f).heightIn(min = 48.dp), contentAlignment = if (expanded) Alignment.TopStart else Alignment.CenterStart) {
                            if (expanded) {
                                AddressBlock(
                                    address,
                                    style = valueStyle,
                                    modifier = Modifier.padding(top = ((48.dp - lineHeightDp) / 2).coerceAtLeast(0.dp))
                                        .testTag(TxDetailTags.FULL_ADDRESS),
                                )
                            } else {
                                Txt(
                                    TxDetailText.shortDrawn(address), valueStyle, colors.ink,
                                    Modifier.testTag(TxDetailTags.SHORT_ADDRESS),
                                )
                            }
                        }
                        Spacer(Modifier.width(4.dp))
                        val chevron = @Composable {
                            Box(Modifier.size(48.dp).copyCentre { h -> if (stack) h + h / 2 else h / 2 }, contentAlignment = Alignment.Center) {
                                Icon(if (expanded) Icons.ChevronUp else Icons.ChevronDown, colors.ink2, ChevronSize)
                            }
                        }
                        if (stack) {
                            Column { chevron(); Spacer(Modifier.size(48.dp)) }
                        } else {
                            Row { chevron(); Spacer(Modifier.size(48.dp)) }
                        }
                    }
                }
            },
            {
                if (activity != null) {
                    CopyIconButton(TxDetailText.COPY_ADDRESS, AppText(R.string.detail_address_clip, StatusChips.name(chain)), address, activity)
                }
            },
        ),
        modifier = Modifier.fillMaxWidth().padding(horizontal = Shapes.gutter),
    ) { (node, copy), constraints ->
        val n = node.first().measure(constraints.copy(minHeight = 0))
        val c = copy.firstOrNull()?.measure(Constraints())
        layout(constraints.maxWidth, n.height) {
            n.place(0, 0)
            if (c != null) {
                val centre = n[CopyCentre].takeIf { it != androidx.compose.ui.layout.AlignmentLine.Unspecified } ?: (n.height / 2)
                c.place(constraints.maxWidth - c.width, centre - c.height / 2)
            }
        }
    }
}

@Composable
fun TxIdFrame(
    hash: String,
    activity: Activity,
    expanded: Boolean,
    onToggle: () -> Unit,
    explorer: (@Composable () -> Unit)?,
) {
    val scale = LocalDensity.current.fontScale
    val stack = LocalConfiguration.current.fontScale >= 1.5f
    Row(
        Modifier.fillMaxWidth().padding(start = Shapes.gutter, end = Shapes.gutter, top = 12.dp).heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(TxDetailText.TX_LABEL, T.meta, colors.ink2, Modifier.weight(1f))
        if (explorer != null) {
            Spacer(Modifier.width(8.dp))
            explorer()
        }
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = Shapes.gutter)) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.sunk)
                .clearAndSetSemantics {
                    contentDescription = TxDetailText.txValue(hash, expanded)
                    role = Role.Button
                    stateDescription = TxDetailText.state(expanded)
                    onClick(label = TxDetailText.txAction(expanded)) { onToggle(); true }
                }
                .clickable(onClick = onToggle)
                .padding(start = TextInset, top = 8.dp, bottom = 8.dp),
        ) {
            Box(Modifier.weight(1f).heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                if (expanded) {
                    HashGrid(hash)
                } else {
                    Txt(
                        TxDetailText.shortDrawn(hash), valueStyle(), colors.ink,
                        Modifier.testTag(TxDetailTags.TX_SHORT),
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            val chevron = @Composable {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(if (expanded) Icons.ChevronUp else Icons.ChevronDown, colors.ink2, ChevronSize)
                }
            }
            if (stack) {
                Column { chevron(); Spacer(Modifier.size(48.dp)) }
            } else {
                Row { chevron(); Spacer(Modifier.size(48.dp)) }
            }
        }
        CopyIconButton(
            TxDetailText.COPY_TX, AppText(R.string.detail_tx_label), hash, activity,
            Modifier.align(Alignment.TopEnd).offset(y = 8.dp + if (stack) 48.dp else 0.dp),
        )
    }
}

@Composable
private fun valueStyle(): TextStyle = TextStyle(
    fontSize = 16.sp, lineHeight = 16.sp * 1.4f,
    color = colors.ink, fontFeatureSettings = "tnum",
).address().upTo(1.6f)

@Composable
private fun HashGrid(hash: String) {
    val style = valueStyle()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val gap = 8.dp * density.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth().testTag(TxDetailTags.TX_GRID)) {
        val cell = remember(style, density) { measurer.measure("0000", style).size.width }
        val lineH = remember(style, density) { measurer.measure("0000", style).size.height }
        val n = TxDetailText.columns(constraints.maxWidth, cell, with(density) { gap.roundToPx() })
        val top = with(density) { ((48.dp.roundToPx() - lineH) / 2).coerceAtLeast(0).toDp() }
        val cellDp = with(density) { cell.toDp() }
        Column(Modifier.padding(top = top), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            TxDetailText.groups(hash).chunked(n).forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    line.forEach { g -> BasicText(g, Modifier.width(cellDp), style = style, maxLines = 1) }
                }
            }
        }
    }
}

@Composable
fun TransactionIdFrameBlock(
    model: AppModel,
    nav: Nav,
    activity: Activity,
    hash: String,
    explorer: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    chain: ChainKind = ChainKind.ETH,
) {
    var linkCopied by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(linkCopied) {
        if (linkCopied > 0) {
            kotlinx.coroutines.delay(4_000)
            linkCopied = 0
        }
    }
    TxIdFrame(
        hash, activity, expanded, onToggle,
        explorer = if (explorer) ({ ExplorerIconButton(model, nav, activity, hash, { linkCopied++ }, chain = chain) }) else null,
    )
    app.flickwallet.ui.SnackSlot(if (linkCopied > 0) Unit else null) {
        androidx.compose.foundation.layout.Column {
            Gap(8.dp)
            Section { Snack(app.flickwallet.model.AppText(app.flickwallet.R.string.update_link_copied)) }
        }
    }
}
