package app.flickwallet.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import app.flickwallet.data.store.WalletRules
import app.flickwallet.model.AppModel
import app.flickwallet.model.SheetRow
import app.flickwallet.model.WalletSheet
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.Divider
import app.flickwallet.ui.FlickTextField
import app.flickwallet.ui.Gap
import app.flickwallet.ui.GroupHeader
import app.flickwallet.ui.Heading
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.Screen
import app.flickwallet.ui.SecondaryButton
import app.flickwallet.ui.Section
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.Sheet
import app.flickwallet.ui.SheetTextButton
import app.flickwallet.ui.Snack
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.ui.fieldBox
import app.flickwallet.ui.spokenAmount

import app.flickwallet.core.ChainKind
import app.flickwallet.model.SendReasons
import app.flickwallet.ui.LocalSheetSettled
object AccountTags {
    const val LIST = "accounts-list"
    const val EDIT = "accounts-edit"
    const val SWITCH = "account-switch-"
    const val ROW = "edit-row-"
    const val RENAME = "edit-rename-"
    const val ACTION = "edit-action-"
    const val ADD = "add-account-"
    const val ADD_WALLET = "add-wallet"
    const val HIDE_ASK = "hide-ask"
    const val SNACK = "edit-snack"
}

internal val AccountsListMinHeight = 136.dp

internal fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

@Composable
fun AccountsSheet(model: AppModel, onClose: () -> Unit, onSwitch: (Long) -> Unit, onEdit: () -> Unit) {
    val items by model.sheetItems.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { model.prefetchSnapshots() }
    LaunchedEffect(Unit) { model.readListedWallets() }
    LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos { }
        android.os.Trace.endAsyncSection("tap:sheet", 0)
    }
    val accounts by model.walletList.collectAsStateWithLifecycle()
    val active by model.wallet.collectAsStateWithLifecycle()
    Sheet(
        "Accounts", onClose, capped = true, draggable = true, openExpanded = WalletSheet.opensExpandedFor(accounts),
        titleAction = { SheetTextButton("Edit", "Edit accounts", onEdit, Modifier.testTag(AccountTags.EDIT)) },
        centred = true,
    ) {
        val state = rememberLazyListState()
        val settled = LocalSheetSettled.current
        val opened = remember { booleanArrayOf(false) }
        LaunchedEffect(active?.id) {
            val id = active?.id ?: return@LaunchedEffect
            val list = snapshotFlow { items }.first { l -> l.any { it is WalletSheet.Item.Account && it.row.id == id } }
            val at = list.indexOfFirst { it is WalletSheet.Item.Account && it.row.id == id }
            if (at < 0) return@LaunchedEffect
            snapshotFlow { settled() }.first { it }
            androidx.compose.runtime.withFrameNanos { }
            if (!opened[0]) {
                opened[0] = true
                if (!state.isScrollInProgress) {
                    state.scrollToItem(0)
                    androidx.compose.runtime.withFrameNanos { }
                }
            }
            revealAtFoot(state, at)
        }
        val sheetColor = colors.raised
        LazyColumn(
            Modifier.weight(1f, fill = false).heightIn(min = AccountsListMinHeight).testTag(AccountTags.LIST).selectableGroup().drawWithContent {
                drawContent()
                val h = 24.dp.toPx().coerceAtMost(size.height / 2)
                if (state.canScrollBackward) {
                    drawRect(Brush.verticalGradient(listOf(sheetColor, sheetColor.copy(alpha = 0f)), startY = 0f, endY = h), size = Size(size.width, h))
                }
                if (state.canScrollForward) {
                    drawRect(
                        Brush.verticalGradient(listOf(sheetColor.copy(alpha = 0f), sheetColor), startY = size.height - h, endY = size.height),
                        topLeft = Offset(0f, size.height - h), size = Size(size.width, h),
                    )
                }
            },
            state = state,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 8.dp, top = 4.dp, end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(items, key = { it.key }) { item ->
                when (item) {
                    is WalletSheet.Item.Header -> Txt(
                        item.name, T.group, colors.ink2,
                        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp)
                            .semantics(mergeDescendants = true) { heading() },
                    )
                    is WalletSheet.Item.Account -> AccountRow(item) { onSwitch(item.row.id) }
                }
            }
        }
    }
}

internal suspend fun revealAtFoot(state: androidx.compose.foundation.lazy.LazyListState, at: Int) {
    val info = state.layoutInfo
    val seen = info.visibleItemsInfo.firstOrNull { it.index == at }
    if (seen != null) {
        val below = seen.offset + seen.size - info.viewportEndOffset
        val above = info.viewportStartOffset - seen.offset
        if (below > 0) state.scrollBy(below.toFloat()) else if (above > 0) state.scrollBy(-above.toFloat())
        return
    }
    if (info.visibleItemsInfo.firstOrNull()?.index?.let { at < it } == true) { state.scrollToItem(at); return }
    state.scrollToItem(at)
    androidx.compose.runtime.withFrameNanos { }
    val now = state.layoutInfo
    val item = now.visibleItemsInfo.firstOrNull { it.index == at } ?: return
    val delta = item.offset - (now.viewportEndOffset - item.size)
    if (delta < 0) state.scrollBy(delta.toFloat())
}

@Composable
private fun AccountRow(item: WalletSheet.Item.Account, onClick: () -> Unit) {
    val r = item.row
    val big = LocalConfiguration.current.fontScale >= 1.5f
    val checkTop = with(LocalDensity.current) { (T.body.lineHeight.toDp() + T.meta.lineHeight.toDp() - 24.dp) / 2 }.coerceAtLeast(0.dp)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag(AccountTags.SWITCH + r.id)
            .clip(RoundedCornerShape(Shapes.card))
            .then(if (r.active) Modifier.background(colors.mutedBg) else Modifier)
            .selectable(selected = r.active, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = spokenRow(r) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.padding(top = checkTop).size(24.dp)) {
            if (r.active) Icon(Icons.CheckActive, colors.accentText, 24.dp)
        }
        Spacer(Modifier.width(12.dp))
        val total: @Composable () -> Unit = {
            if (r.total != null) {
                Txt(r.total, T.body, maxLines = 1, speak = false)
            } else {
                Box(Modifier.width(72.dp).height(14.dp).clip(RoundedCornerShape(4.dp)).background(colors.lineStrong))
            }
        }
        val nameStyle = if (r.active) T.bodyMedium else T.body
        Column(Modifier.weight(1f)) {
            if (big) {
                Txt(r.name, nameStyle, maxLines = 2)
                total()
            } else {
                Row(verticalAlignment = Alignment.Top) {
                    Txt(r.name, nameStyle, modifier = Modifier.weight(1f), maxLines = 2)
                    Spacer(Modifier.width(12.dp))
                    total()
                }
            }
            Txt(r.shortAddress.replace("…", "…\u200B"), T.meta, colors.ink2)
            r.pending?.let { Txt(it, T.meta, colors.warn, speak = false) }
        }
    }
}

private fun spokenRow(r: SheetRow, hidden: Boolean = false): String = listOfNotNull(
    r.name,
    r.total?.let(::spokenAmount) ?: "balance not read yet",
    if (hidden) "hidden" else null,
    "address ${r.shortAddress.substringBefore('…')} ending ${r.shortAddress.substringAfter('…')}",
    r.pending?.let(::spokenAmount),
).joinToString(", ")

@Composable
private fun ActionLink(text: String, color: androidx.compose.ui.graphics.Color, spoken: String, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).testTag(tag)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = spoken }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(text, T.ui.copy(fontWeight = FontWeight.SemiBold), color, maxLines = 1, speak = false) }
}

@Composable
private fun ShowHideButton(name: String, hidden: Boolean, tag: String, onClick: () -> Unit) =
    VisibilityButton(
        if (hidden) AssetState.Glyph.EYE_OFF else AssetState.Glyph.EYE,
        fixed = hidden,
        role = Role.Button,
        modifier = Modifier.testTag(tag),
        said = {
            contentDescription = if (hidden) "Show $name" else "Hide $name"
            onClick { onClick(); true }
        },
        onClick = onClick,
    )

@Composable
fun EditAccountsScreen(nav: Nav, model: AppModel, activity: Activity?) {
    val items by model.editItems.collectAsStateWithLifecycle()
    val accounts by model.walletList.collectAsStateWithLifecycle()
    val solana by model.solanaAddresses.collectAsStateWithLifecycle()
    val tron by model.tronAddresses.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    var hideAsk by remember { mutableStateOf<SheetRow?>(null) }
    var adding by remember { mutableStateOf(false) }
    var added by remember { mutableStateOf<Long?>(null) }
    var snack by remember { mutableStateOf<RemovedSnack?>(null) }
    snack?.let { s -> LaunchedEffect(s) { runCatching { s.result.await() }; kotlinx.coroutines.delay(UNDO_MS); if (snack === s) snack = null } }
    var undoing by remember { mutableStateOf<kotlinx.coroutines.Deferred<AppModel.AccountAdd?>?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    failed?.let { f -> LaunchedEffect(f) { kotlinx.coroutines.delay(UNDO_MS); if (failed == f) failed = null } }
    val headers = items.any { it is WalletSheet.EditItem.Header }
    Box(Modifier.fillMaxSize()) {
        Screen(pane = "Edit accounts", title = "Edit accounts", onBack = { nav.back() }) {
            for (item in items) {
                androidx.compose.runtime.key(item.key) {
                    when (item) {
                        is WalletSheet.EditItem.Header -> GroupHeader(item.name)
                        is WalletSheet.EditItem.Account -> {
                            val e = accounts.firstOrNull { it.id == item.row.id }
                            EditRow(
                                item,
                                eth = e?.address,
                                btc = e?.btcAddress,
                                tron = tron[item.row.id], sol = solana[item.row.id],
                                bring = added == item.row.id,
                                onRename = { nav.push(Route.RenameAccount(item.row.id)) },
                                onAction = { a ->
                                    val r = item.row
                                    when (a) {
                                        WalletSheet.Action.SHOW -> scope.launch { model.showAccount(r.id) }
                                        WalletSheet.Action.HIDE -> if (r.zero && r.pending == null) scope.launch { model.hideAccount(r.id) } else hideAsk = r
                                        WalletSheet.Action.REMOVE -> if (snack?.id != r.id) {
                                            val s = RemovedSnack(r.id, r.name, model.startRemove(r.id))
                                            snack = s
                                            failed = null
                                            scope.launch { if (s.result.await() !is AppModel.AccountRemove.Removed && snack === s) snack = null }
                                        }
                                    }
                                },
                            )
                        }
                        is WalletSheet.EditItem.AddAccount -> AddAccountRow(item, headers) {
                            if (adding) return@AddAccountRow
                            adding = true
                            snack = null
                            scope.launch {
                                try {
                                    runCatching { undoing?.await() }
                                    var r = model.addAccount(item.groupId, activate = false)
                                    if (r == AppModel.AccountAdd.NeedsAuth && activity != null) r = model.addAccountWithAuth(activity, item.groupId, activate = false, subtitle = item.walletName)
                                    if (r is AppModel.AccountAdd.Added) {
                                        added = r.id
                                        val name = model.walletList.value.firstOrNull { it.id == r.id }?.name
                                        if (name != null) view.announceForAccessibility("$name added")
                                    }
                                } finally {
                                    adding = false
                                }
                            }
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = Shapes.gutter, vertical = 24.dp)) {
                SecondaryButton("Add wallet", { nav.push(Route.AddWallet) }, Modifier.fillMaxWidth().testTag(AccountTags.ADD_WALLET))
            }
            if (snack != null || failed != null) Spacer(Modifier.height(68.dp))
        }
        snack?.let { s ->
            Snack(
                "${s.name} removed", "Undo",
                onAction = {
                    snack = null
                    val u = model.undoRemove(s.result)
                    undoing = u
                    scope.launch { (u.await() as? AppModel.AccountAdd.Failed)?.let { failed = it.message } }
                },
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                    .padding(start = Shapes.gutter, end = Shapes.gutter, bottom = 16.dp).testTag(AccountTags.SNACK),
                actionLabel = "Undo removing ${s.name}",
            )
        }
        if (snack == null) failed?.let { f ->
            Snack(f, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = Shapes.gutter, end = Shapes.gutter, bottom = 16.dp).testTag(AccountTags.SNACK))
        }
    }
    hideAsk?.let { r ->
        HideDialog(r, onCancel = { hideAsk = null }, onHide = {
            hideAsk = null
            scope.launch { model.hideAccount(r.id) }
        })
    }
}

internal const val UNDO_MS = 5_000L

private class RemovedSnack(val id: Long, val name: String, val result: kotlinx.coroutines.Deferred<AppModel.AccountRemove>)

@Composable
private fun EditRow(
    item: WalletSheet.EditItem.Account,
    eth: String?,
    btc: String?,
    tron: String?, sol: String?,
    bring: Boolean,
    onRename: () -> Unit,
    onAction: (WalletSheet.Action) -> Unit,
) {
    val r = item.row
    var open by remember { mutableStateOf(false) }
    var addressH by remember { mutableIntStateOf(0) }
    val big = LocalConfiguration.current.fontScale >= 1.5f
    val ink = if (item.hidden) colors.ink2 else colors.ink
    val addresses = item.keysOk && eth != null
    val requester = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    if (bring) LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; requester.bringIntoView() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).testTag(AccountTags.ROW + r.id)
            .bringIntoViewRequester(requester)
            .then(if (addresses) Modifier.clickable(onClickLabel = "Addresses for ${r.name}", role = Role.Button) { open = true } else Modifier)
            .semantics(mergeDescendants = true) { contentDescription = spokenRow(r, item.hidden) }
            .padding(start = Shapes.gutter, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            val total: @Composable () -> Unit = { Txt(r.total ?: "—", T.body, ink, maxLines = 1, speak = false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Txt(r.name, T.body, ink, Modifier.weight(1f, fill = false), maxLines = 2)
                    Pencil(r.name, AccountTags.RENAME + r.id, onRename)
                }
                if (!big) {
                    Spacer(Modifier.width(12.dp))
                    total()
                }
            }
            if (big) total()
            if (addresses) {
                Box(Modifier.onSizeChanged { addressH = it.height }) {
                    Txt(r.shortAddress.replace("…", "…\u200B"), T.uiRegular, colors.ink2)
                    if (open) AddressesPopover(mapOf(ChainKind.ETH to eth, ChainKind.BTC to btc, ChainKind.TRON to tron, ChainKind.SOLANA to sol), addressH) { open = false }
                }
            }
            r.pending?.let { Txt(it, T.uiRegular, colors.warn, speak = false) }
        }
        Box(Modifier.widthIn(min = 88.dp), contentAlignment = Alignment.CenterEnd) {
            when (item.action) {
                WalletSheet.Action.SHOW -> ShowHideButton(r.name, hidden = true, AccountTags.ACTION + r.id) { onAction(WalletSheet.Action.SHOW) }
                WalletSheet.Action.HIDE -> ShowHideButton(r.name, hidden = false, AccountTags.ACTION + r.id) { onAction(WalletSheet.Action.HIDE) }
                WalletSheet.Action.REMOVE -> ActionLink("Remove", colors.danger, "Remove ${r.name}", AccountTags.ACTION + r.id) { onAction(WalletSheet.Action.REMOVE) }
                null -> {}
            }
        }
    }
    Box(Modifier.padding(start = Shapes.gutter)) { Divider(0.dp) }
}

@Composable
private fun Pencil(name: String, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.layout { m, _ ->
            val target = 48.dp.roundToPx()
            val p = m.measure(androidx.compose.ui.unit.Constraints.fixed(target, target))
            val glyph = 18.dp.roundToPx()
            val gap = 8.dp.roundToPx()
            layout(gap + glyph, 0) { p.place(gap - (target - glyph) / 2, -target / 2) }
        },
    ) {
        Box(
            Modifier.size(48.dp).clip(CircleShape).testTag(tag).clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = "Rename $name" },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Edit, colors.ink2, 18.dp) }
    }
}

@Composable
private fun AddAccountRow(item: WalletSheet.EditItem.AddAccount, headers: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag(AccountTags.ADD + item.groupId)
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = if (headers) "Add account to ${item.walletName}" else "Add account"
                role = Role.Button
                onClick { onClick(); true }
            }
            .padding(horizontal = Shapes.gutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) { Icon(Icons.Plus, colors.accentText, 24.dp) }
        Spacer(Modifier.width(12.dp))
        Txt("Add account", T.ui.copy(fontWeight = FontWeight.Medium), colors.accentText)
    }
}

@Composable
internal fun HideDialog(r: SheetRow, onCancel: () -> Unit, onHide: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onCancel, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(
            Modifier.statusBarsPadding().padding(horizontal = 24.dp, vertical = 12.dp).imePadding().fillMaxWidth()
                .clip(RoundedCornerShape(Shapes.sheet)).background(colors.raised).padding(24.dp)
                .testTag(AccountTags.HIDE_ASK)
                .semantics { paneTitle = "Hide ${r.name}?" },
        ) {
            Heading("Hide ${r.name}?", T.title)
            Gap(12.dp)
            val total = r.total ?: "—"
            Txt(
                total, T.body.copy(fontWeight = FontWeight.Medium), colors.ink,
                Modifier.clearAndSetSemantics {
                    contentDescription = (if (r.total != null) "Total ${spokenAmount(r.total)}" else "Total not known yet") + ". It gets no notifications while hidden."
                },
            )
            r.pending?.let { Txt(it, T.uiRegular, colors.warn) }
            Gap(24.dp)
            Box(Modifier.semantics { }) {
                PlainPair(onCancel, onHide, r.name)
            }
        }
    }
}

@Composable
private fun PlainPair(onCancel: () -> Unit, onHide: () -> Unit, name: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SecondaryButton("Cancel", onCancel, Modifier.weight(1f))
        Box(Modifier.weight(1f).semantics { contentDescription = "Hide $name" }) { SecondaryButton("Hide", onHide, Modifier.fillMaxWidth()) }
    }
}

@Composable
fun AccountRenameScreen(nav: Nav, model: AppModel, id: Long) {
    val accounts by model.walletList.collectAsStateWithLifecycle()
    val own = accounts.firstOrNull { it.id == id }
    var text by remember { mutableStateOf(own?.name ?: "") }
    var focused by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val check = WalletRules.checkName(text, accounts.filter { it.id != id }.map { it.name })
    val unchanged = text.trim() == own?.name?.trim()
    val inUse = check is WalletRules.NameCheck.Taken
    val ok = check == WalletRules.NameCheck.Ok && !unchanged
    Screen(
        pane = "Rename",
        title = "Rename",
        onBack = { nav.back() },
        bottom = {
            Box(Modifier.semantics { if (unchanged) stateDescription = "Name unchanged" }) {
                PrimaryButton("Save", {
                    scope.launch { if (model.renameAccount(id, text) == WalletRules.NameCheck.Ok) nav.back() }
                }, Modifier.fillMaxWidth(), enabled = ok)
            }
        },
    ) {
        Section {
            Gap(8.dp)
            Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).fieldBox(focused, inUse, colors).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                FlickTextField(
                    text,
                    { v ->
                        if (v.trim().length <= WalletRules.MAX_NAME) text = v
                        else view.announceForAccessibility("24 character limit")
                    },
                    Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { focused = it.isFocused }.semantics {
                        contentDescription = "Account name"
                        if (inUse) error("Name in use")
                    },
                    textStyle = T.body.copy(color = colors.ink),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                )
            }
            if (inUse) {
                Gap(8.dp)
                Txt("Name in use", T.uiRegular, colors.danger, Modifier.padding(start = 16.dp).semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
}

@Composable
fun KeysDifferScreen(nav: Nav, title: String) {
    Screen(pane = title, title = title, onBack = { nav.back() }) {
        Section {
            Gap(8.dp)
            Txt(SendReasons.helper(SendReasons.KEYS_DIFFER)!!, T.body, colors.ink2)
        }
    }
}
