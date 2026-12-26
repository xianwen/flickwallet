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

    val note: String get() = "Middle differs from ${when {
        isOwn -> "your own address"
        sent -> "an address you sent to"
        else -> "your wallet ${name ?: ""}".trimEnd()
    }}."

    val label: String get() = when {
        isOwn -> "Your address"
        sent -> sentDay?.let { "Sent here $it" } ?: "Sent here before"
        else -> name?.let { "Your wallet $it" } ?: "Your address"
    }
}

@Composable
internal fun LookAlikeNote(la: ReviewLookAlike?) {
    if (la == null) return
    Note(la.note, colors.dangerSoft, colors.danger, Icons.Alert)
    Gap(16.dp)
}

@Composable
internal fun ReviewToNotes(la: ReviewLookAlike?, isOwn: Boolean, known: Boolean) {
    if (la != null) {
        Gap(16.dp)
        Txt(la.label, T.meta, colors.ink2)
        Gap(8.dp)
        AddressBlock(la.match, color = colors.ink2, highlight = la.groups.toSet())
        if (la.groups.isNotEmpty()) Txt("Groups ${la.groups.first() + 1} to ${la.groups.last() + 1} differ.", T.uiRegular, colors.danger)
    }
    if (isOwn) {
        Gap(16.dp)
        Note(SendText.SELF_SEND, colors.warnSoft, colors.warn, Icons.Alert)
    } else if (la == null && !known) {
        Gap(16.dp)
        Note("New address", colors.warnSoft, colors.warn, Icons.Alert)
    }
}

@Composable
internal fun ReviewToLabel(spoken: String, ownName: String?) {
    val label = @Composable { Txt("To", T.meta, colors.ink2, Modifier.semantics { contentDescription = spoken }) }
    if (ownName == null) label() else LabelBar(minHeight = 48.dp, trailing = { OwnWalletPill(ownName) }) { label() }
}

@Composable
internal fun LookAlikeButtons(amountText: String, armed: Boolean, onArm: (Boolean) -> Unit, signing: Boolean, canSend: Boolean, idle: Boolean, onEdit: () -> Unit, onSend: () -> Unit) {
    Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        ButtonPair(
            "Edit address", { if (!signing) { onArm(false); onEdit() } },
            if (armed) "Tap again to send $amountText" else "Send anyway",
            { if (idle) { if (armed) onSend() else onArm(true) } },
            rightEnabled = canSend, rightDanger = true,
        )
    }
}
