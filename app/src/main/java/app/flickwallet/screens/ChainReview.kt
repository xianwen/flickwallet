package app.flickwallet.screens

import app.flickwallet.model.UsdText
import androidx.compose.ui.res.stringResource
import app.flickwallet.R
import app.flickwallet.model.AppText
import android.app.Activity
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import app.flickwallet.ui.Shapes
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.math.BigInteger
import app.flickwallet.core.Network
import app.flickwallet.data.chain.tron.TronSendPlan
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.send.FeeMath
import app.flickwallet.data.send.SendPlan
import app.flickwallet.model.AppModel
import app.flickwallet.model.BtcSendFlow
import app.flickwallet.model.ChainSendFlow
import app.flickwallet.model.SendText
import app.flickwallet.model.TronSendFlow
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.AddressBlock
import app.flickwallet.ui.ButtonPair
import app.flickwallet.ui.Gap
import app.flickwallet.ui.LabelValue
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.Section
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.model.speaksAmount

import app.flickwallet.core.ChainKind
import app.flickwallet.data.format.AmountUsd
import app.flickwallet.data.price.PricePair
import app.flickwallet.data.price.UsdPrices
import app.flickwallet.fee.FeeAsset
import app.flickwallet.fee.FeeCents
import app.flickwallet.fee.FeeModel
import app.flickwallet.fee.FeePrices
import app.flickwallet.fee.FeeRowText
import app.flickwallet.model.DetailRows
import app.flickwallet.model.FeeTiers
import app.flickwallet.model.ReviewRows
import app.flickwallet.model.SolanaSendFlow
import app.flickwallet.ui.Card
internal data class ReviewRow(
    val label: String,
    val value: String?,
    val suffix: String? = null,
    val suffixSpoken: String? = null,
    val spoken: String? = null,
)

internal class ReviewSpec(
    val amount: BigInteger,
    val usd: String?,
    val usdFirst: Boolean,
    val chainName: String,
    val cardRows: List<ReviewRow> = emptyList(),
    val fee: (@Composable () -> Unit)? = null,
    val leftAfter: List<ReviewRows.Row>?,
)

@Composable
fun ChainReviewScreen(nav: Nav, f: ChainSendFlow<*>, model: AppModel) {
    when (f) {
        is BtcSendFlow -> ChainReview(nav, f, model, btcReviewSpec(f) ?: return)
        is TronSendFlow -> ChainReview(nav, f, model, tronReviewSpec(f, model) ?: return)
        is SolanaSendFlow -> ChainReview(nav, f, model, solanaReviewSpec(f, model) ?: return)
    }
}

@Composable
private fun <P : SendPlan> ChainReview(nav: Nav, f: ChainSendFlow<P>, model: AppModel, spec: ReviewSpec) {
    val walletList by model.walletList.collectAsStateWithLifecycle()
    val names by model.accountNames.collectAsStateWithLifecycle()
    val to = f.recipient ?: return
    val amt = spec.amount
    val phase = f.phase
    val reviewed = f.sendPlan()
    val label = stringResource(R.string.review_send_amount, f.amountLabel(amt))
    val la = f.lookAlike?.let { m -> ReviewLookAlike(to, m, f.ownAddress, f.sentTo, f.chain) { a -> f.walletAt(a)?.let(names::of) } }
    DisposableEffect(f) { onDispose { f.reviewActions.invalidate() } }
    val leave = {
        model.endSend()
        nav.popTo { it == Route.Home }
    }
    val exit = f.reviewActions.exit { if (phase != null) leave() else nav.back() }
    val status = rememberSendStatus(model, f.chain, onRefresh = { f.reload() }, shown = phase == null, read = f)
    ReviewFrame(
        pane = stringResource(R.string.review_title),
        title = stringResource(if (phase is ChainSendFlow.Phase.Sent) R.string.outcome_sent else R.string.review_title),
        status = status,
        signing = phase is ChainSendFlow.Phase.Signing,
        onBack = exit,
        sendError = f.sendError,
        keyInvalidated = f.keyInvalidated,
        reviewLines = phase == null || phase is ChainSendFlow.Phase.Signing,
        checking = f.checking && phase == null,
        showFailure = phase == null,
        buttons = {
            val send = reviewed?.let { f.reviewActions.command(it, la != null) { plan -> f.send(plan) } }
            when (phase) {
                is ChainSendFlow.Phase.Sent, is ChainSendFlow.Phase.Failed -> {
                    (phase as? ChainSendFlow.Phase.Failed)?.let { Txt(it.message, T.uiRegular, colors.danger); Gap(8.dp) }
                    ButtonPair(stringResource(R.string.outcome_view_activity), { leave(); model.openActivity(nav) }, stringResource(R.string.action_done), { leave() })
                }
                else -> if (f.checking && phase == null && la == null) {
                    PrimaryButton(label, {}, Modifier.fillMaxWidth(), enabled = false, disabledReason = stringResource(R.string.review_checking_network), round = true)
                } else if (status.unavailable != null) {
                    PrimaryButton(label, {}, Modifier.fillMaxWidth(), enabled = false, round = true, unavailable = status.unavailable, onUnavailable = status.blocked)
                } else if (la != null) {
                    LookAlikeButtons(
                        f.amountLabel(amt), send, signing = phase is ChainSendFlow.Phase.Signing,
                        canSend = phase == null && !f.checking && send != null && nav.idle, onEdit = exit,
                    )
                } else {
                    PrimaryButton(label, send?.run ?: app.flickwallet.ui.NoAction, Modifier.fillMaxWidth(), enabled = phase == null && send != null && nav.idle, round = true)
                }
            }
        },
    ) {
        Section {
            Txt(f.amountLabel(amt), T.big)
            val usd = @Composable { spec.usd?.let { u -> Txt(u, T.body, colors.ink2, Modifier.speaksAmount(u)) } }
            if (spec.usdFirst) usd()
            when (phase) {
                ChainSendFlow.Phase.Signing -> { Gap(8.dp); Txt(stringResource(R.string.outcome_sending), T.body, colors.ink2) }
                is ChainSendFlow.Phase.Sent -> { Gap(8.dp); Txt(stringResource(R.string.outcome_sent_pending), T.body, colors.accentText) }
                else -> {}
            }
            if (!spec.usdFirst) usd()
            Gap(24.dp)
            LookAlikeNote(la)
        }
        ReviewRoute(
            from = if (walletList.size >= 2) names.of(f.entry) else null,
            network = DetailRows.network(f.chain, model.coreNetwork),
        ) {
            Column(Modifier.padding(end = Shapes.rail)) {
                ReviewToLabel(stringResource(R.string.review_to_address, spec.chainName), if (la == null && !f.isOwnAddress) f.ownWallet?.let(names::of) else null)
                Gap(8.dp)
                AddressBlock(to, bright = la == null, highlight = la?.groups.orEmpty().toSet())
                LookAlikeCompare(la)
            }
        }
        Section {
            ReviewToNotes(la, f.isOwnAddress, known = to in f.sentTo || f.ownWallet != null, saved = model.addressBook.pickedFor(f.chain, to), compare = false)
        }
        if (spec.cardRows.isNotEmpty()) Gap(16.dp)
        if (spec.cardRows.isNotEmpty()) Card(rowPad = 16.dp) {
            spec.cardRows.forEach { r ->
                if (r.value == null) LabelValue(r.label, AmountUsd.DASH, centered = true)
                else LabelValue(r.label, r.value, valueSuffix = r.suffix, suffixSpoken = r.suffixSpoken, spoken = r.spoken, live = true, centered = true,
                    splitGap = if (f.chain == ChainKind.SOLANA) 8.dp else 16.dp)
            }
        }
        spec.fee?.invoke()
        spec.leftAfter?.let { rows ->
            Gap(12.dp)
            LeftAfterCard(rows)
        }
        Gap(24.dp)
    }
}

@Composable
private fun btcReviewSpec(f: BtcSendFlow): ReviewSpec? {
    if (f.recipient == null) return null
    val amt = f.amountFor(f.tier) ?: f.amount ?: return null
    val all = BtcSendFlow.Tier.entries
    val shown = FeeTiers.shown(all) { t -> FeeTiers.btcSame(f.plan(t), f.rate(t)) }
    val (pick, movedFrom) = FeeTiers.settle(all, shown, f.tier, f.tierMovedFrom)
    if ((pick != f.tier || movedFrom != f.tierMovedFrom) && f.phase == null) androidx.compose.runtime.SideEffect { f.tier = pick; f.tierMovedFrom = movedFrom }
    return ReviewSpec(
        amount = amt,
        usd = f.usd(amt)?.let { UsdText.usd(it) },
        usdFirst = false,
        chainName = "Bitcoin",
        fee = {
            Gap(20.dp)
            Section { Txt(stringResource(R.string.label_fee), T.title, colors.ink, Modifier.semantics { heading() }) }
            Gap(8.dp)
            FeeTierCard(
                SendText.TRANSACTION_FEE,
                shown.map { t ->
                    val p = f.plan(t)
                    val rate = p?.let { FeeTiers.satPerVb(it.feeSat, it.vbytes) } ?: f.rate(t)
                    val fee = p?.let { BigInteger.valueOf(it.feeSat) }
                    val (main, sub) = BtcFeeText.tier(fee, fee?.let { f.usd(it) })
                    FeeTier(t, t.label, rate?.let { FeeTiers.satVb(it) }, t.time, main, sub, enabled = p != null, timeSpoken = t.timeSpoken)
                },
                pick, { f.tier = it; f.tierMovedFrom = null }, enabled = f.phase == null,
            )
            f.plan(pick)?.let { p ->
                val fee = BigInteger.valueOf(p.feeSat)
                val sent = BigInteger.valueOf(p.amountSat)
                FeeMath.highFeePercent(fee, sent, f.usd(fee), f.usd(sent))?.let { pct ->
                    Section { ErrorLine(BtcFeeText.highFee(pct), colors.warn) }
                }
            }
        },
        leftAfter = f.plan(pick)?.let { p ->
            ReviewRows.leftAfter(
                AssetId.BTC, f.spendable?.let { f.balance }, BigInteger.valueOf(p.amountSat), AssetId.BTC, null, BigInteger.valueOf(p.feeSat),
                usd = { units, _ -> f.usd(units) },
            )
        },
    )
}

@Composable
private fun tronReviewSpec(f: TronSendFlow, model: AppModel): ReviewSpec? {
    val reviewed = f.sendPlan()
    val amt = reviewed?.amount ?: f.amount ?: return null
    val price by androidx.compose.runtime.remember { model.prices.observe(PricePair.TRX_USD) }.collectAsStateWithLifecycle(null)
    val answer = price?.let { HomeFormat.usableAnswer(it, System.currentTimeMillis()) }
    val prices = FeePrices { if (it == FeeAsset.TRX) answer else null }
    fun row(label: String, sun: Long?): ReviewRow {
        if (sun == null) return ReviewRow(label, null)
        val fee = FeeModel.display(
            BigInteger.valueOf(sun), FeeAsset.TRX, prices, model.net.showUsd, FeeCents.HALF_UP,
        )
        val r = FeeRowText.of(label, fee)
        return ReviewRow(r.label, r.value, r.suffix, r.suffixSpoken, r.stateSpoken)
    }
    val saved by model.savedPrices.collectAsStateWithLifecycle()
    fun usdPrices(asset: AssetId) = UsdPrices.forSend(saved?.prices, asset, PricePair.TRX_USD, answer)
    return ReviewSpec(
        amount = amt,
        usd = if (model.net.showUsd) usdPrices(f.asset)?.let { Money.usdValue(amt, f.asset, it) }?.let { UsdText.usd(it) } else null,
        usdFirst = true,
        chainName = "Tron",
        cardRows = listOfNotNull(
            row(ReviewRows.ESTIMATED_FEE, reviewed?.fee?.toLong()),
            if (reviewed == null || reviewed.worstSun != reviewed.fee.toLong()) row(ReviewRows.MAX_FEE, reviewed?.worstSun) else null,
        ),
        leftAfter = reviewed?.let { p ->
            ReviewRows.leftAfter(
                f.asset, f.inputs?.let { f.balance }, p.amount, AssetId.TRX, f.inputs?.balanceSun?.let { BigInteger.valueOf(it) }, BigInteger.valueOf(p.worstSun),
                usd = { units, asset -> if (model.net.showUsd) usdPrices(asset)?.let { Money.usdValue(units, asset, it) } else null },
            )
        },
    )
}

@Composable
private fun solanaReviewSpec(f: SolanaSendFlow, model: AppModel): ReviewSpec? {
    val p = f.sendPlan()
    val amt = p?.amount ?: f.amount ?: return null
    val usd by model.amountUsd.collectAsStateWithLifecycle()
    val prices = FeePrices { usd.prices.answer(it.pair) }
    fun row(label: String, units: BigInteger): ReviewRow {
        val fee = FeeModel.display(units, FeeAsset.SOL, prices, true)
        val r = FeeRowText.of(label, fee)
        return ReviewRow(r.label, r.value, r.suffix, r.suffixSpoken, r.stateSpoken)
    }
    return ReviewSpec(
        amount = amt, usd = usd.usdValue(amt, f.asset)?.let(UsdText::usd), usdFirst = true, chainName = "Solana",
        cardRows = if (p == null) listOf(ReviewRow(stringResource(R.string.label_fee), null)) else buildList {
            add(row(AppText(R.string.label_fee), p.fee))
            if (p.rent.signum() > 0) add(row(AppText(R.string.send_account_setup), p.rent))
        },
        leftAfter = p?.let {
            ReviewRows.leftAfter(f.asset, f.balance, amt, AssetId.SOL, f.sol, p.cost) { units, asset ->
                usd.usdValue(units, asset)
            }
        },
    )
}
