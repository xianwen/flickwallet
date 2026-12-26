package app.flickwallet.screens

import androidx.compose.ui.platform.LocalConfiguration
import app.flickwallet.data.send.SpeedUpQuote
import app.flickwallet.model.SpeedUpText
import android.app.Activity
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.clearAndSetSemantics
import app.flickwallet.ui.FlickTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.math.BigInteger
import kotlinx.coroutines.delay
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.send.FeeMath
import app.flickwallet.data.send.LookAlike
import app.flickwallet.data.send.QuoteResult
import app.flickwallet.model.SendFlow
import app.flickwallet.model.SendText
import app.flickwallet.model.SendFlow.Phase
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.AddressBlock
import app.flickwallet.ui.ButtonPair
import app.flickwallet.ui.Divider
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Heading
import app.flickwallet.ui.Icon
import app.flickwallet.ui.IconButton
import app.flickwallet.ui.Icons
import app.flickwallet.ui.LabelValue
import app.flickwallet.ui.LinkButton
import app.flickwallet.ui.Note
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.Screen
import app.flickwallet.ui.SecondaryButton
import app.flickwallet.ui.Section
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.StepRow
import app.flickwallet.ui.StepState
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.speaksAmount
import app.flickwallet.ui.spokenAmount
import app.flickwallet.ui.colors
import app.flickwallet.ui.fieldBox
import app.flickwallet.ui.shortAddress
import app.flickwallet.ui.spokenShortAddress


import app.flickwallet.core.ChainKind
import app.flickwallet.data.format.Explorer
import app.flickwallet.data.format.RejectText
import app.flickwallet.data.store.TxStatus
import app.flickwallet.model.AppModel
import app.flickwallet.model.FeeTiers
import app.flickwallet.model.ReviewRows
import app.flickwallet.model.UnsentText
import app.flickwallet.screens.GroupTitle
import app.flickwallet.ui.Card
import app.flickwallet.ui.CoinIcon
import app.flickwallet.ui.Dir
import app.flickwallet.ui.LabelBar
import app.flickwallet.ui.OwnWalletPill
internal const val INVALID_AMOUNT = "Invalid amount"

@Composable
internal fun ErrorLine(text: String, color: Color = colors.danger, icon: Boolean = true, spoken: String? = null, top: androidx.compose.ui.unit.Dp = 8.dp) {
    Row(Modifier.padding(top = top).semantics { liveRegion = LiveRegionMode.Assertive }, verticalAlignment = Alignment.CenterVertically) {
        if (icon) {
            Icon(Icons.Alert, color, 20.dp)
            Spacer(Modifier.width(8.dp))
        }
        Txt(text, T.uiRegular, color, if (spoken != null) Modifier.semantics { contentDescription = spoken } else Modifier)
    }
}

@Composable
fun ReviewScreen(nav: Nav, f: SendFlow, activity: Activity) {
    androidx.compose.runtime.LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos { }
        android.os.Trace.endAsyncSection("tap:review", 0)
    }
    if (f.isSpeedUp) {
        SpeedUpReview(nav, f, activity)
        return
    }
    val to = f.recipient ?: return
    val amt = f.amount ?: return
    val q = f.okQuote
    val reviewed = f.reviewed
    val match = f.lookAlike
    val pane = if (match != null) "Review. Address warning" else "Review"
    val label = "Send ${Money.reviewWithUnit(amt, f.asset)}"
    LaunchedEffect(Unit) { f.keepFresh() }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { f.armed = false } }
    val status = rememberSendStatus(f.appModel, ChainKind.ETH, onRefresh = { f.requote() }, shown = f.phase == null, read = f)
    val unavailable = status.unavailable
    ReviewFrame(
        pane = pane,
        title = "Review",
        status = status,
        signing = { f.phase == Phase.SIGNING },
        onBack = { nav.back() },
        sendError = f.sendError,
        keyInvalidated = f.keyInvalidated,
        buttons = {
            val sendIt: () -> Unit = {
                if (reviewed != null) f.launchSend(activity, reviewed) {
                    if (nav.top == Route.Review || nav.top is Route.Send) {
                        nav.popTo { it is Route.Send }
                        nav.replaceTop(Route.Outcome)
                    }
                }
            }
            val noFee = q != null && f.noEthForFee
            if (noFee) {
                val o = f.option!!
                val maxUsd = f.usd(o.maxCost, AssetId.ETH)
                Txt(
                    SendText.noEthForFee(o.maxCost, f.ethSpendable, feeUsd = maxUsd), T.uiRegular, colors.danger,
                    Modifier.semantics { contentDescription = SendText.noEthForFee(o.maxCost, f.ethSpendable, ::spokenAmount, maxUsd) },
                )
                Gap(8.dp)
            }
            when {
                unavailable != null && match == null -> PrimaryButton(label, {}, Modifier.fillMaxWidth(), enabled = false, round = true, unavailable = unavailable, onUnavailable = status.blocked)
                q == null && match == null -> PrimaryButton(label, {}, Modifier.fillMaxWidth(), enabled = false, disabledReason = if (f.quote is QuoteResult.FeeOverLimit) SendText.FEE_OVER_LIMIT else f.waitingText(), round = true)
                match != null -> Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    ButtonPair(
                        "Edit address", {
                            if (f.phase != Phase.SIGNING) {
                                f.armed = false
                                nav.back()
                            }
                        },
                        if (f.armed) "Tap again to send ${Money.reviewWithUnit(amt, f.asset)}" else "Send anyway",
                        { if (nav.idle) { if (f.armed) sendIt() else f.armed = true } },
                        rightEnabled = f.phase == null && !noFee && unavailable == null && q != null, rightDanger = true,
                        rightUnavailable = unavailable, onRightUnavailable = status.blocked,
                    )
                }
                else -> PrimaryButton(label, { if (nav.idle) sendIt() }, Modifier.fillMaxWidth(), enabled = f.phase == null && !noFee, disabledReason = if (noFee) "Not enough ETH for the fee." else null, round = true)
            }
        },
    ) {
        val la = match?.let { m ->
            val known = f.known(m)
            val day = known?.lastAt?.takeIf { it > 0 }?.let { HomeFormat.day(it, System.currentTimeMillis()) }
            ReviewLookAlike(to, m, f.from.address, if (known?.sentTo == true) setOf(m) else emptySet(), ChainKind.ETH, day) { a -> f.ownWalletName(a) }
        }
        Section {
            Txt(Money.reviewWithUnit(amt, f.asset), T.big)
            f.usd(amt, f.asset)?.let { Money.usd(it).let { u -> Txt(u, T.body, colors.ink2, Modifier.speaksAmount(u)) } }
            Gap(24.dp)
            LookAlikeNote(la)
        }
        val groups = match?.let { LookAlike.differingGroups(to, it, ChainKind.ETH) } ?: emptyList()
        AddressFieldBlock(
            label = "To",
            spokenLabel = "To, Ethereum address",
            address = to,
            ownName = if (match == null && !f.isOwnAddress) f.ownWallet?.name else null,
            activity = null,
            highlight = groups.toSet(),
            selectable = true,
            oneNode = false,
            bright = match == null,
        )
        Section {
            ReviewToNotes(la, f.isOwnAddress, known = !f.firstTime)
            if (q?.recipientIsContract == true) {
                Gap(16.dp)
                Note("Contract address. Check it accepts ${f.asset.symbol}.", colors.warnSoft, colors.warn, Icons.Alert)
            }
            Gap(20.dp)
        }
        Card(rowPad = 16.dp) {
            if (f.manyWallets) LabelValue("From", f.from.name, centered = true)
            LabelValue("Network", f.networkName, centered = true)
        }
        q?.replaces?.let { old ->
            Section {
                Gap(16.dp)
                Note(
                    "Replaces your unsent ${Money.reviewWithUnit(old.amount, old.asset)}. Only one can go through.",
                    colors.warnSoft, colors.warn, Icons.Alert,
                )
                Gap(8.dp)
                AddressBlock(old.counterparty ?: "", color = colors.ink2, selectable = true)
                Gap(8.dp)
            }
        }
        if (q == null) {
            Section {
                val waiting = f.waitingText()
                if (waiting != null) {
                    Txt(waiting, T.uiRegular, colors.ink2)
                } else if (f.quote is QuoteResult.FeeOverLimit) {
                    Txt(SendText.FEE_OVER_LIMIT, T.uiRegular, colors.danger)
                }
            }
        } else {
            Gap(20.dp)
            Section { Txt("Fee", T.title, colors.ink, Modifier.semantics { heading() }) }
            Gap(8.dp)
            val shown = FeeTiers.shown(q.options) { it.expectedCost to it.maxFeePerGas }
            val (pickSpeed, movedFrom) = FeeTiers.settle(q.options.map { it.speed }, shown.map { it.speed }, f.option!!.speed, f.speedMovedFrom)
            val pick = q.options.first { it.speed == pickSpeed }
            if ((pickSpeed != f.speed || movedFrom != f.speedMovedFrom) && f.phase == null) androidx.compose.runtime.SideEffect { f.speed = pickSpeed; f.speedMovedFrom = movedFrom }
            FeeTierCard(
                SendText.TRANSACTION_FEE,
                shown.map { o ->
                    val eth = FeeTiers.eth6(o.expectedCost)
                    val usd = f.feeUsd(o)?.takeIf { it.signum() > 0 }?.let { SendText.feeUsd(it) }
                    FeeTier(o.speed, o.speed.label, FeeTiers.gwei(o.expectedCost, o.gasLimit), o.wait?.text, usd ?: eth, if (usd != null) eth else null, timeSpoken = o.wait?.spoken)
                },
                pick.speed, { f.speed = it; f.speedMovedFrom = null }, enabled = f.phase == null,
            )
            val o = f.option!!
            val pct = FeeMath.highFeePercent(o.expectedCost, if (f.asset == AssetId.ETH) amt else null, f.feeUsd(o), f.usd(amt, f.asset))
            if (pct != null) {
                val share = if (pct >= FeeMath.HIGH_FEE_PERCENT_CAP) "over 999%" else "$pct%"
                Section { ErrorLine("Fee $share of amount", colors.warn) }
            }
            if (FeeMath.feeAboveWarn(o.expectedCost)) Section { ErrorLine(SendText.highFee(o.expectedCost, f.feeUsd(o)), colors.warn) }
            Gap(12.dp)
            LeftAfterCard(
                ReviewRows.leftAfter(
                    f.asset, if (f.asset == AssetId.ETH) f.ethSpendable else f.spendable, amt, AssetId.ETH, f.ethSpendable, o.maxCost,
                    usd = f::usd,
                ),
            )
        }
    }
}

@Composable
internal fun LeftAfterCard(rows: List<ReviewRows.Row>) {
    if (rows.isEmpty()) return
    Card(rowPad = 16.dp) {
        rows.forEach { r -> LabelValue(r.label, r.value, sub = r.usd, spokenValue = r.spokenValue, centered = true) }
    }
}

@Composable
private fun SpeedUpReview(nav: Nav, f: SendFlow, activity: Activity) {
    val amt = f.amount ?: return
    val q = f.okQuote
    val res = f.speedUpResult
    val reviewed = f.reviewed
    val o = f.option
    LaunchedEffect(Unit) { f.keepFresh() }
    fun fee(wei: BigInteger): String = Money.feeEth(wei).replace(' ', ' ') + (f.usd(wei, AssetId.ETH)?.let { " (${Money.usd(it)})" } ?: "")
    val went = res is SpeedUpQuote.Done
    val loading = res == null || (q == null && f.quoting && res !is SpeedUpQuote.Unavailable)
    val blocked: String? = when (res) {
        is SpeedUpQuote.OverLimit -> SpeedUpText.OVER_LIMIT
        is SpeedUpQuote.NoEth -> SpeedUpText.NO_ETH
        is SpeedUpQuote.NotPending -> SpeedUpText.NOT_PENDING
        is SpeedUpQuote.Unavailable -> f.waitingText() ?: SpeedUpText.NO_FEE
        else -> null
    }
    val ready = res is SpeedUpQuote.Ok && q != null && o != null
    val leaveSpeedUp: () -> Unit = {
        f.close()
        nav.back()
    }
    val status = rememberSendStatus(f.appModel, ChainKind.ETH, onRefresh = { f.requote() }, shown = !went)
    val chip = status.chip
    Screen(
        pane = SpeedUpText.PANE,
        title = "Review",
        onBack = { if (f.phase != Phase.SIGNING) leaveSpeedUp() },
        chip = status.chipView,
        bottom = {
            status.bottom()
            f.sendError?.let {
                Txt(it, T.uiRegular, colors.danger)
                Gap(8.dp)
            }
            if (blocked != null && !went && !(chip != null && res is SpeedUpQuote.Unavailable)) {
                Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { Txt(blocked, T.uiRegular, colors.danger) }
                Gap(8.dp)
            }
            if (ready && LocalConfiguration.current.fontScale >= 1.5f) {
                Box(Modifier.clearAndSetSemantics { }) { Txt(SpeedUpText.bigFontLine(fee(o!!.expectedCost)), T.uiRegular, colors.ink) }
                Gap(8.dp)
            }
            val sign: () -> Unit = {
                if (nav.idle && reviewed != null && f.speedUpMatches) f.launchSend(activity, reviewed) {
                    if (nav.top == Route.Review) {
                        nav.popTo { it is Route.TxDetail }
                        nav.replaceTop(Route.Outcome)
                    }
                }
            }
            when {
                went -> PrimaryButton("Close", leaveSpeedUp, Modifier.fillMaxWidth())
                res is SpeedUpQuote.OverLimit || res is SpeedUpQuote.NotPending ->
                    PrimaryButton(SpeedUpText.BACK_TO_DETAILS, leaveSpeedUp, Modifier.fillMaxWidth())
                status.unavailable != null -> PrimaryButton(SpeedUpText.SPEED_UP, {}, Modifier.fillMaxWidth(), enabled = false, unavailable = status.unavailable, onUnavailable = status.blocked)
                res is SpeedUpQuote.Unavailable && f.waitingText() == null ->
                    PrimaryButton(SpeedUpText.SPEED_UP, {}, Modifier.fillMaxWidth(), enabled = false, disabledReason = blocked)
                else -> {
                    val desc = if (ready) "${SpeedUpText.SPEED_UP}, new fee ${fee(o!!.expectedCost)}" else SpeedUpText.SPEED_UP
                    PrimaryButton(
                        SpeedUpText.SPEED_UP, sign, Modifier.fillMaxWidth().semantics { contentDescription = desc },
                        enabled = ready && f.phase == null && f.speedUpMatches,
                        disabledReason = if (loading) SpeedUpText.LOADING_REASON else blocked,
                    )
                }
            }
        },
    ) {
        Section {
            f.fromWallet?.let { FromBlock(it.name, it.address); Gap(16.dp) }
            Txt(Money.reviewWithUnit(amt, f.asset), T.big)
            f.usd(amt, f.asset)?.let { Txt(Money.usd(it), T.body, colors.ink2) }
            Gap(16.dp)
            Divider(0.dp)
        }
        if (went) {
            Section {
                Gap(16.dp)
                Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    Note(if ((res as SpeedUpQuote.Done).ownReceipt) SpeedUpText.ALREADY_THROUGH else SpeedUpText.CHECKING)
                }
            }
        } else {
            GroupTitle(SendText.TRANSACTION_FEE)
            Card {
                f.oldFee()?.let { LabelValue(SpeedUpText.OLD_FEE, fee(it), valueColor = colors.ink2) }
                if (ready) {
                    LabelValue(SpeedUpText.NEW_FEE, fee(o!!.expectedCost))
                } else if (loading) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Txt(SpeedUpText.NEW_FEE, T.body, colors.ink2, Modifier.weight(1f))
                        Box(Modifier.width(112.dp).height(14.dp).clip(RoundedCornerShape(7.dp)).background(colors.line))
                    }
                }
            }
            if (ready || loading) {
                Section {
                    Gap(16.dp)
                    Note(SpeedUpText.REPLACE_NOTE, colors.warnSoft, colors.warn, Icons.Alert)
                    if (ready && FeeMath.feeAboveWarn(o!!.expectedCost)) {
                        Gap(12.dp)
                        Note(
                            "Fee ${Money.feeEth(o.expectedCost)} is high. Check it.",
                            colors.warnSoft, colors.warn, Icons.Alert,
                        )
                    }
                }
            }
        }
        Section {
            Gap(16.dp)
            Txt("To, Ethereum address", T.meta, colors.ink2)
            Gap(8.dp)
            AddressBlock(f.recipient ?: f.speedUpOf?.counterparty ?: "", selectable = true)
            Gap(20.dp)
        }
        Card {
            LabelValue("Token", f.asset.symbol)
            LabelValue("Network", f.networkName)
        }
        Gap(16.dp)
    }
}

@Composable
fun OutcomeScreen(
    nav: Nav,
    model: AppModel,
    f: SendFlow,
    activity: Activity,
    confirmedAtMs: Long?,
    onViewActivity: () -> Unit,
    onDone: () -> Unit,
    earlierMined: Boolean = false,
    rowStatus: TxStatus? = null,
    unsent: UnsentText.Ui? = null,
    onSendAgain: () -> Unit = {},
    onViewSend: (Long) -> Unit = {},
) {
    val amt = f.sent?.amount ?: f.amount ?: BigInteger.ZERO
    val asset = f.sent?.asset ?: f.asset
    val to = f.sent?.to ?: f.recipient ?: ""
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(f.phase) {
        slow = false
        if (f.phase == Phase.SENDING) {
            delay(10_000)
            slow = true
        }
    }
    val now = System.currentTimeMillis()
    val nothing = f.nothingToSpeedUp
    val title = when (f.phase) {
        Phase.SENT -> if (f.isSpeedUp) SpeedUpText.RESULT_SPED else "Sent"
        Phase.REJECTED -> if (nothing) SpeedUpText.RESULT_NOTHING else if (f.isSpeedUp) SpeedUpText.RESULT_REFUSED else "Not sent"
        Phase.NO_ANSWER -> "No answer yet"
        Phase.UNSENT -> unsent?.title ?: "Sent"
        else -> "Sending"
    }
    val u = unsent.takeIf { f.phase == Phase.UNSENT }
    Screen(
        pane = title,
        onSystemBack = { if (f.phase != Phase.SENDING || slow) onDone() },
        bottom = {
            when (f.phase) {
                Phase.SENT -> ButtonPair("View activity", onViewActivity, "Done", onDone)
                Phase.REJECTED if nothing -> ButtonPair("View activity", onViewActivity, "Done", onDone)
                Phase.REJECTED if f.isSpeedUp -> ButtonPair("Close", onDone, SpeedUpText.BACK_TO_DETAILS, {
                    val original = f.speedUpOf
                    onDone()
                    if (original != null) nav.push(Route.TxDetail(original.id))
                })
                Phase.REJECTED -> ButtonPair("Close", onDone, "Back to review", {
                    f.backToReview()
                    nav.replaceTop(Route.Send(f.asset, fixed = model.sendPicker?.fixed != null))
                    nav.push(Route.Review)
                })
                Phase.NO_ANSWER -> ButtonPair("Close", onDone, "Send now", { if (nav.idle) f.sendNow() })
                Phase.UNSENT -> {
                    val a = u?.sentAction ?: UnsentText.Action.VIEW_ACTIVITY
                    ButtonPair(a.label, {
                        when (a) {
                            UnsentText.Action.SEND_AGAIN -> onSendAgain()
                            UnsentText.Action.VIEW_ACTIVITY -> onViewActivity()
                            else -> u?.link?.let { onViewSend(it.id) } ?: onViewActivity()
                        }
                    }, "Done", onDone)
                }
                else -> if (slow) {
                    SecondaryButton("Leave", onDone, Modifier.fillMaxWidth())
                }
            }
        },
    ) {
        Section {
            Gap(Tight.gap(24.dp))
            val dir = when (f.phase) {
                Phase.SENT -> if (f.isSpeedUp) Dir.PENDING else Dir.OUT
                Phase.UNSENT -> u?.dir ?: Dir.FAILED
                Phase.REJECTED -> if (nothing) null else if (f.isSpeedUp) Dir.PENDING else Dir.FAILED
                else -> Dir.PENDING
            }
            CoinIcon(asset.symbol, dir, Tight.coin(), colors.page)
            Gap(Tight.gap(16.dp))
            Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Heading(title, modifier = if (u != null) Modifier.semantics { contentDescription = "${u.title}. ${u.explanation}" } else Modifier)
            }
            Gap(12.dp)
            val big = Money.reviewWithUnit(amt, asset)
            if (u != null) Txt(big, T.big, colors.ink2, Modifier.semantics { contentDescription = u.spokenAmount(spokenAmount(big)) }, speak = false) else Txt(big, T.big)
            val usd = f.usd(amt, asset)
            val toLine = if (usd != null) "${Money.usd(usd)} to ${shortAddress(to)}" else "To ${shortAddress(to)}"
            val toSaid = if (usd != null) "${spokenAmount(Money.usd(usd))} to ${spokenShortAddress(to)}" else "To ${spokenShortAddress(to)}"
            val ownTo = f.ownWalletAt(to)
            if (ownTo == null) {
                Txt(toLine, T.body, colors.ink2, Modifier.semantics { contentDescription = toSaid })
            } else {
                LabelBar(
                    Modifier.clearAndSetSemantics { contentDescription = "$toSaid, your wallet, ${ownTo.name}" }
                        .padding(end = Shapes.rail - Shapes.gutter),
                    minHeight = 0.dp,
                    trailing = { OwnWalletPill(ownTo.name) },
                ) { Txt(toLine, T.body, colors.ink2) }
            }
            if (u != null) {
                Gap(12.dp)
                Txt(u.explanation, T.body, colors.ink2, Modifier.semantics { hideFromAccessibility() })
            }
            Gap(16.dp)
        }
        val signedT = HomeFormat.timeAlone(f.signedAtMs, now)
        when (f.phase) {
            Phase.REJECTED if nothing -> {
                StepRow("Signed", StepState.DONE, signedT)
                Section {
                    Gap(12.dp)
                    Note(if (earlierMined) SpeedUpText.RESULT_NOTHING_NOTE else SpeedUpText.RESULT_NOTHING_CHECKING)
                }
            }
            Phase.REJECTED if f.isSpeedUp -> {
                StepRow(if (f.stoppedHere) "Stopped on this phone" else "Rejected by Ethereum", StepState.DONE)
                Section {
                    Gap(12.dp)
                    Note(
                        if (f.stoppedHere) SpeedUpText.RESULT_STOPPED_NOTE
                        else SpeedUpText.resultRefusedNote(RejectText.shortReason(f.rejectMessage)),
                    )
                }
            }
            Phase.REJECTED -> {
                StepRow(if (f.stoppedHere) "Stopped on this phone" else "Rejected by Ethereum", StepState.DONE)
                Section {
                    Gap(12.dp)
                    Note(f.rejectReason(), colors.dangerSoft, colors.danger, Icons.Alert)
                    f.rejectMessage?.takeIf { !f.stoppedHere }?.let { m ->
                        var open by remember { mutableStateOf(false) }
                        Gap(8.dp)
                        LinkButton(if (open) "Hide details" else "Details", { open = !open })
                        if (open) Txt(m, T.uiRegular, colors.ink2)
                    }
                }
            }
            Phase.NO_ANSWER -> {
                StepRow("Signed", StepState.DONE, signedT)
                Section {
                    Gap(12.dp)
                    Note(SendText.STILL_SENDING, colors.warnSoft, colors.warn, Icons.Alert)
                    f.sendError?.let {
                        Gap(12.dp)
                        Note(it, colors.dangerSoft, colors.danger, Icons.Alert)
                    }
                }
            }
            Phase.SENT, Phase.UNSENT -> {
                StepRow("Signed", StepState.DONE, signedT)
                StepRow(f.sentStep, StepState.DONE, f.sentAtMs.takeIf { it > 0 }?.let { HomeFormat.timeAlone(it, now) })
                when {
                    u != null -> StepRow(u.lastStep, u.marker, HomeFormat.timeAlone(u.stepAtMs, now))
                    confirmedAtMs != null -> StepRow("Confirmed ${HomeFormat.time(confirmedAtMs, now)}", StepState.DONE)
                    else -> StepRow("Waiting for confirmation", StepState.ACTIVE)
                }
                f.hash?.let { h ->
                    Gap(16.dp)
                    model.net.testnetRowValue?.let {
                        Card { LabelValue("Network", it) }
                        Gap(16.dp)
                    }
                    TransactionIdBlock(
                        model, nav, activity, h,
                        explorer = Explorer.shows(
                            rowStatus ?: TxStatus.PENDING, h,
                        ),
                    )
                }
            }
            else -> {
                StepRow("Signed", if (f.phase == Phase.SIGNING) StepState.ACTIVE else StepState.DONE, if (f.phase == Phase.SIGNING) null else signedT)
                StepRow(f.sendingStep, StepState.ACTIVE)
                StepRow("Waiting for confirmation", StepState.WAITING)
            }
        }
    }
}

@Composable
internal fun FromBlock(name: String, address: String) {
    val short = shortAddress(address)
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clearAndSetSemantics { contentDescription = "From $name, ${address.take(6)} ending ${address.takeLast(4)}" }
            .clip(RoundedCornerShape(12.dp)).background(colors.raised)
            .border(1.dp, colors.lineStrong, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt("From", T.meta, colors.ink2)
        androidx.compose.foundation.layout.Spacer(Modifier.width(12.dp))
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            Txt(name, T.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), maxLines = 1)
            Txt(short, T.meta, colors.ink2)
        }
    }
}
