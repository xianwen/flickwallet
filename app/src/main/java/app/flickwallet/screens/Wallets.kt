package app.flickwallet.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.graphics.graphicsLayer
import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import app.flickwallet.ui.FlickTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import app.flickwallet.data.store.WalletRules
import app.flickwallet.R
import app.flickwallet.model.AppModel
import app.flickwallet.model.AppText
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.Divider
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Heading
import app.flickwallet.ui.Icon
import app.flickwallet.ui.IconButton
import app.flickwallet.ui.Icons
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.Screen
import app.flickwallet.ui.Section
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.ui.fieldBox

import app.flickwallet.ui.ButtonPair
import app.flickwallet.ui.Card
import app.flickwallet.ui.GroupHeader
import app.flickwallet.ui.LocalInCard
object WalletTags {
    const val NAME = "wallet-name"
    const val MENU = "addresses-menu"
    const val PILL = "testnet-pill"
    const val GEAR = "settings-gear"
    const val PAGER = "wallet-pager"
}

internal data class WalletBarPages(val name: Int, val indicator: Int)

internal fun walletBarPages(position: Float, count: Int): WalletBarPages {
    val displayed = kotlin.math.floor(position + 0.5f).toInt().coerceIn(0, count - 1)
    return WalletBarPages(name = displayed, indicator = displayed)
}

@Composable
private fun WalletIndicator(count: Int, page: Int) {
    Box(Modifier.clearAndSetSemantics { }) {
        if (count > 5) {
            Txt(AppText(R.string.wallets_page_of, page + 1, count), T.meta, colors.ink2, maxLines = 1)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(count) { i ->
                    Box(
                        Modifier.size(8.dp).clip(androidx.compose.foundation.shape.CircleShape)
                            .then(if (i == page) Modifier.background(colors.ink) else Modifier.border(1.dp, colors.lineStrong, androidx.compose.foundation.shape.CircleShape)),
                    )
                }
            }
        }
    }
}

@Composable
fun WalletBar(
    names: List<String>,
    active: Int,
    position: (() -> Float)?,
    onName: () -> Unit,
    onSettings: () -> Unit,
    onStep: (Int) -> Unit,
    testnet: String? = null,
) {
    val n = names.size
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val shape = RoundedCornerShape(8.dp)
    val pos = position?.invoke() ?: active.toFloat()
    val pages by remember(position, active, n) {
        derivedStateOf { walletBarPages(position?.invoke() ?: active.toFloat(), n) }
    }
    val from = kotlin.math.floor(pos).toInt().coerceIn(0, n - 1)
    val frac = (pos - kotlin.math.floor(pos)).coerceIn(0f, 1f)
    val second = frac >= 0.5f && from + 1 < n
    val shown = names[pages.name]
    val vis = if (second) 2 * frac - 1 else 1 - 2 * frac.coerceAtMost(if (from + 1 < n) 1f else 0f)
    val dy = (1 - vis) * 8f * (if (second) 1 else -1)
    val nameRow = @Composable {
        Row(
            Modifier.heightIn(min = 48.dp).clip(shape)
                .then(if (pressed) Modifier.border(2.dp, colors.accent, shape) else Modifier)
                .testTag(WalletTags.NAME)
                .clickable(press, null, role = Role.Button, onClick = onName)
                .clearAndSetSemantics {
                    contentDescription = AppText(R.string.wallets_switch_account, names[active])
                    role = Role.Button
                    liveRegion = LiveRegionMode.Polite
                    onClick { onName(); true }
                    if (n > 1) {
                        stateDescription = AppText(R.string.wallets_account_of, active + 1, n)
                        customActions = listOfNotNull(
                            if (active + 1 < n) CustomAccessibilityAction(AppText(R.string.wallets_next_account, names[active + 1])) { onStep(1); true } else null,
                            if (active > 0) CustomAccessibilityAction(AppText(R.string.wallets_previous_account, names[active - 1])) { onStep(-1); true } else null,
                        )
                    }
                }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val big = androidx.compose.ui.platform.LocalConfiguration.current.fontScale >= 1.5f
            Txt(
                shown, T.title, maxLines = if (big) 2 else 1,
                modifier = Modifier.weight(1f, fill = false).graphicsLayer { alpha = vis.coerceIn(0f, 1f); translationY = dy * density },
            )
            if (n > 1) {
                Spacer(Modifier.width(6.dp))
                Icon(Icons.ChevronDown, colors.ink2, 20.dp)
            }
        }
    }
    val trailing = @Composable {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (n > 1) {
                Spacer(Modifier.width(8.dp))
                WalletIndicator(n, pages.indicator)
            }
            Spacer(Modifier.width(4.dp))
            Box(Modifier.testTag(WalletTags.GEAR)) { IconButton(Icons.Gear, AppText(R.string.settings_title), onSettings) }
        }
    }
    val pill = @Composable { if (testnet != null) Box(Modifier.testTag(WalletTags.PILL)) { TestnetPill(testnet) } }
    androidx.compose.ui.layout.Layout(
        contents = listOf(nameRow, pill, trailing),
        modifier = Modifier.fillMaxWidth().padding(start = Shapes.homeAxis - 12.dp, end = 12.dp),
    ) { (nm, pl, tr), c ->
        val w = c.maxWidth
        val loose = c.copy(minWidth = 0, minHeight = 0)
        val bar = 56.dp.roundToPx()
        val t = tr.first().measure(loose)
        val p = pl.firstOrNull()?.measure(loose)
        val inlinePill = p?.let { it.width + 8.dp.roundToPx() - 12.dp.roundToPx() } ?: 0
        val chevron = if (n > 1) 26.dp.roundToPx() else 0
        val nameRoom = w - t.width - inlinePill - 24.dp.roundToPx() - chevron
        val stacked = p != null && nameRoom < WALLET_NAME_MIN.roundToPx()
        val room = (w - t.width - if (stacked) 0 else inlinePill).coerceAtLeast(0)
        val m = nm.first().measure(loose.copy(maxWidth = room))
        val top = maxOf(bar, m.height, t.height)
        val pillLine = if (stacked && p != null) p.height + 8.dp.roundToPx() else 0
        layout(w, top + pillLine) {
            m.place(0, (top - m.height) / 2)
            t.place(w - t.width, (top - t.height) / 2)
            if (p != null) {
                if (stacked) p.place(12.dp.roundToPx(), top)
                else p.place(m.width - 12.dp.roundToPx() + 8.dp.roundToPx(), (top - p.height) / 2)
            }
        }
    }
}

@Composable
internal fun WalletAccountName(wallet: String, account: String, walletStyle: androidx.compose.ui.text.TextStyle, accountStyle: androidx.compose.ui.text.TextStyle, big: Boolean, modifier: Modifier) {
    androidx.compose.ui.layout.Layout(
        contents = listOf(
            { Txt(wallet, walletStyle, colors.ink2, maxLines = if (big) 2 else 1) },
            { Txt(account, accountStyle, maxLines = if (big) 2 else 1) },
        ),
        modifier = modifier,
    ) { (wm, am), c ->
        val gap = 8.dp.roundToPx()
        val avail = c.maxWidth
        val loose = c.copy(minWidth = 0, minHeight = 0)
        val reserve = minOf(wm.first().maxIntrinsicWidth(c.maxHeight), WALLET_NAME_RESERVE.roundToPx())
        val a = am.first().measure(loose.copy(maxWidth = (avail - gap - reserve).coerceAtLeast(0)))
        val w = wm.first().measure(loose.copy(maxWidth = (avail - gap - a.width).coerceAtLeast(0)))
        val h = maxOf(a.height, w.height)
        layout((w.width + gap + a.width).coerceAtMost(avail), h) {
            w.place(0, (h - w.height) / 2)
            a.place(w.width + gap, (h - a.height) / 2)
        }
    }
}

internal val WALLET_NAME_RESERVE = 56.dp

internal val WALLET_NAME_MIN = 96.dp

@Composable
fun RenameScreen(nav: Nav, model: AppModel, groupId: Long) {
    val w by model.wallet.collectAsStateWithLifecycle()
    val groupList by model.walletGroups.collectAsStateWithLifecycle()
    val walletList by model.walletList.collectAsStateWithLifecycle()
    val group = groupList.firstOrNull { it.id == groupId }
    var text by remember(group?.id) { mutableStateOf(group?.name ?: w?.name ?: "") }
    var focused by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val others = if (group != null) WalletRules.taken(WalletRules.NameKind.WALLET, groupList.filter { it.id != group.id }.map { it.stored })
        else WalletRules.taken(WalletRules.NameKind.ACCOUNT, walletList.filter { it.id != w?.id }.map { it.stored })
    val check = WalletRules.checkName(text, others)
    val error = when (check) {
        WalletRules.NameCheck.Empty -> AppText(R.string.rename_enter_name)
        is WalletRules.NameCheck.Taken -> AppText(R.string.rename_taken, check.name)
        WalletRules.NameCheck.TooLong, WalletRules.NameCheck.Ok -> null
    }
    Screen(
        pane = AppText(R.string.rename_wallet),
        title = AppText(R.string.rename_wallet),
        onBack = { nav.back() },
        bottom = {
            PrimaryButton(AppText(R.string.rename_save), {
                scope.launch {
                    val r = if (group != null) model.renameWallet(group.id, text) else model.rename(text)
                    if (r == WalletRules.NameCheck.Ok) nav.back()
                }
            }, Modifier.fillMaxWidth(), enabled = check == WalletRules.NameCheck.Ok)
        },
    ) {
        Section {
            Gap(8.dp)
            Txt(AppText(R.string.rename_name), T.uiRegular, colors.ink2)
            Gap(8.dp)
            Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).fieldBox(focused, error != null, colors).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                FlickTextField(
                    text,
                    { v -> if (v.trim().length <= WalletRules.MAX_NAME) text = v },
                    Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics {
                        contentDescription = AppText(R.string.rename_name)
                        if (error != null) error(error)
                    },
                    textStyle = T.body.copy(color = colors.ink),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                )
            }
            error?.let {
                Gap(8.dp)
                Row(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Alert, colors.danger, 20.dp)
                    Spacer(Modifier.width(8.dp))
                    Txt(it, T.uiRegular, colors.danger)
                }
            }
            Gap(8.dp)
            Txt(AppText(R.string.rename_count, text.trim().length, WalletRules.MAX_NAME), T.uiRegular, colors.ink2)
        }
    }
}

@Composable
fun RemoveWalletDialog(name: String, body: String, needsTyping: Boolean, onConfirm: () -> Unit, onCancel: () -> Unit, accounts: List<Pair<String, String>> = emptyList()) {
    var typed by remember { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    val ok = !needsTyping || WalletRules.typedNameMatches(typed, name)
    app.flickwallet.ui.ModalWindow(onDismiss = onCancel) {
        Column(
            Modifier.statusBarsPadding().padding(horizontal = 24.dp, vertical = 12.dp).imePadding().fillMaxWidth()
                .clip(RoundedCornerShape(Shapes.sheet)).background(colors.raised).padding(24.dp)
                .semantics { paneTitle = AppText(R.string.wallet_remove_question, name) },
        ) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Heading(AppText(R.string.wallet_remove_question, name), T.title)
                if (accounts.isNotEmpty()) {
                    Gap(12.dp)
                    accounts.forEach { (account, total) ->
                        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.Top) {
                            Txt(account, T.body, modifier = Modifier.weight(1f), maxLines = 2)
                            Spacer(Modifier.width(12.dp))
                            Txt(total, T.body, maxLines = 1)
                        }
                        Gap(4.dp)
                    }
                }
                Gap(12.dp)
                Txt(body, T.uiRegular, colors.ink2)
                if (needsTyping) {
                    Gap(16.dp)
                    Txt(AppText(R.string.wallet_remove_type, name), T.uiRegular, colors.ink2)
                    Gap(8.dp)
                    Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).fieldBox(focused, false, colors).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                        FlickTextField(
                            typed, { typed = it },
                            Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics { contentDescription = AppText(R.string.wallet_remove_type, name) },
                            textStyle = T.body.copy(color = colors.ink),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                        )
                    }
                }
            }
            Gap(24.dp)
            ButtonPair(AppText(R.string.action_cancel), onCancel, AppText(R.string.action_remove), onConfirm, rightEnabled = ok, rightDanger = true)
        }
    }
}

@Composable
internal fun GroupTitle(text: String) = GroupHeader(text)


