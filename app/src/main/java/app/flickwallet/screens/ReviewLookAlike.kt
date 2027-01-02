package app.flickwallet.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.flickwallet.data.send.LookAlike
import app.flickwallet.model.SendText
import app.flickwallet.model.AppText
import app.flickwallet.R
import androidx.compose.ui.res.stringResource
import app.flickwallet.ui.AddressBlock
import app.flickwallet.ui.ButtonPair
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Icons
import app.flickwallet.ui.Note
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

import app.flickwallet.core.ChainKind
import app.flickwallet.ui.LabelBar
import app.flickwallet.ui.OwnWalletPill
internal class ReviewLookAlike(val to: String, val match: String, own: String?, sentTo: Set<String>, chain: ChainKind, private val sentDay: String? = null, walletName: (String) -> String?) {
    private val isOwn = own != null && LookAlike.same(match, own, chain)
    private val sent = sentTo.any { LookAlike.same(it, match, chain) }
    private val name = walletName(match)
    val groups: List<Int> = LookAlike.differingGroups(to, match, chain)

    val note: String get() = when {
        isOwn -> AppText(R.string.lookalike_own)
        sent -> AppText(R.string.lookalike_sent)
        name != null && name.isNotBlank() -> AppText(R.string.lookalike_wallet_named, name.trimEnd())
        else -> AppText(R.string.lookalike_wallet)
    }

    val label: String get() = when {
        isOwn -> AppText(R.string.lookalike_label_own)
        sent -> sentDay?.let { AppText(R.string.lookalike_label_sent_day, it) } ?: AppText(R.string.lookalike_label_sent)
        else -> name?.let { AppText(R.string.lookalike_label_wallet, it) } ?: AppText(R.string.lookalike_label_own)
    }
}

@Composable
internal fun LookAlikeNote(la: ReviewLookAlike?) {
    if (la == null) return
    Note(la.note, colors.dangerSoft, colors.danger, Icons.Alert)
    Gap(16.dp)
}

@Composable
internal fun ReviewToNotes(
    la: ReviewLookAlike?,
    isOwn: Boolean,
    known: Boolean,
    saved: app.flickwallet.data.store.BookEntry? = null,
    compare: Boolean = true,
) {
    if (saved != null) {
        Gap(12.dp)
        Txt(stringResource(R.string.book_picked, saved.name, app.flickwallet.model.DetailRows.network(saved.chain, saved.network)), T.uiRegular, colors.ink2)
    }
    if (compare) LookAlikeCompare(la)
    if (isOwn) {
        Gap(16.dp)
        Note(SendText.SELF_SEND, colors.warnSoft, colors.warn, Icons.Alert)
    } else if (la == null && !known) {
        Gap(16.dp)
        Note(stringResource(R.string.review_new_address), colors.warnSoft, colors.warn, Icons.Alert)
    }
}

@Composable
internal fun LookAlikeCompare(la: ReviewLookAlike?) {
    if (la == null) return
    Gap(16.dp)
    Txt(la.label, T.meta, colors.ink2)
    Gap(8.dp)
    AddressBlock(la.match, color = colors.ink2, highlight = la.groups.toSet())
    if (la.groups.isNotEmpty()) Txt(stringResource(R.string.lookalike_groups_differ, la.groups.first() + 1, la.groups.last() + 1), T.uiRegular, colors.danger)
}

@Composable
internal fun ReviewToLabel(spoken: String, ownName: String?) {
    val label = @Composable { Txt(stringResource(R.string.label_to), T.meta, colors.ink2, Modifier.semantics { contentDescription = spoken }) }
    if (ownName == null) label() else LabelBar(minHeight = 48.dp, trailing = { OwnWalletPill(ownName) }) { label() }
}

@Composable
internal fun LookAlikeButtons(
    amountText: String,
    command: app.flickwallet.model.ReviewActions.Command?,
    signing: Boolean,
    canSend: Boolean,
    onEdit: () -> Unit,
    unavailable: String? = null,
    onUnavailable: (() -> Unit)? = null,
) {
    Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        ButtonPair(
            stringResource(R.string.review_edit_address), onEdit,
            if (command?.confirm == true) stringResource(R.string.review_tap_again, amountText) else stringResource(R.string.review_send_anyway),
            command?.run ?: app.flickwallet.ui.NoAction,
            rightEnabled = canSend && command != null, rightDanger = true, leftEnabled = !signing,
            rightUnavailable = unavailable, onRightUnavailable = onUnavailable,
        )
    }
}
