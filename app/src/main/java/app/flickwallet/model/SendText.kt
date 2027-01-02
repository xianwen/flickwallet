package app.flickwallet.model

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import app.flickwallet.core.CoreFailure
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.send.BroadcastGuard

import app.flickwallet.data.send.NothingSentReason
import app.flickwallet.data.store.NonceHeldException
import app.flickwallet.R
object SendText {
    val NO_FEE: String get() = AppText(R.string.fee_none)

    val TRANSACTION_FEE: String get() = AppText(R.string.fee_transaction)

    val FEE_PAID: String get() = AppText(R.string.label_fee)
    val ESTIMATED_FEE: String get() = AppText(R.string.fee_estimated)

    val SELF_SEND: String get() = AppText(R.string.review_self_send)

    val FEE_OVER_LIMIT: String get() = AppText(R.string.fee_over_limit)

    val STILL_SENDING: String get() = AppText(R.string.outcome_still_sending)
    val OFFLINE: String get() = AppText(R.string.chip_offline)

    data class Target(val amount: String, val ending: String)

    fun target(amount: BigInteger, asset: AssetId, to: String) = Target(Money.reviewWithUnit(amount, asset), to.takeLast(4))

    fun promptTitle(t: Target): String = AppText(R.string.send_prompt_title, t.amount, t.ending)
    fun promptTitle(amount: BigInteger, asset: AssetId, to: String): String = promptTitle(target(amount, asset, to))

    fun padLine(t: Target): String = AppText(R.string.send_pad_line, t.amount, t.ending)
    fun padLine(amount: BigInteger, asset: AssetId, to: String): String = padLine(target(amount, asset, to))

    fun speedName(s: app.flickwallet.data.send.Speed): String = AppText(
        when (s) {
            app.flickwallet.data.send.Speed.SLOW -> R.string.speed_slow
            app.flickwallet.data.send.Speed.NORMAL -> R.string.speed_normal
            app.flickwallet.data.send.Speed.FAST -> R.string.speed_fast
        },
    )

    fun waitText(w: app.flickwallet.data.send.EthWait): String = AppText(
        when (w) {
            app.flickwallet.data.send.EthWait.ABOUT_15_SEC -> R.string.wait_15_sec
            app.flickwallet.data.send.EthWait.ABOUT_30_SEC -> R.string.wait_30_sec
            app.flickwallet.data.send.EthWait.ONE_MIN_OR_MORE -> R.string.wait_1_min_more
        },
    )

    fun waitSpoken(w: app.flickwallet.data.send.EthWait): String = AppText(
        when (w) {
            app.flickwallet.data.send.EthWait.ABOUT_15_SEC -> R.string.wait_15_sec_spoken
            app.flickwallet.data.send.EthWait.ABOUT_30_SEC -> R.string.wait_30_sec_spoken
            app.flickwallet.data.send.EthWait.ONE_MIN_OR_MORE -> R.string.wait_1_min_more_spoken
        },
    )

    val CLOSED: String get() = AppText(R.string.unsent_closed)
    val OTHER_WALLET: String get() = AppText(R.string.unsent_other_wallet)
    val CHANGED: String get() = AppText(R.string.unsent_changed)
    val OTHER_NETWORK: String get() = AppText(R.string.unsent_other_network)

    fun nothingSent(why: NothingSentReason, error: Throwable?): String? = when (why) {
        NothingSentReason.CLOSED -> CLOSED
        NothingSentReason.OTHER_WALLET -> OTHER_WALLET
        NothingSentReason.CHANGED,
        NothingSentReason.EXPIRED -> CHANGED
        NothingSentReason.OTHER_NETWORK -> OTHER_NETWORK
        NothingSentReason.FAILED -> error?.let(::failure)
        NothingSentReason.WATCH_ONLY -> AppText(R.string.watch_only_no_send)
        NothingSentReason.CANCELLED,
        NothingSentReason.KEY_INVALIDATED -> null
    }

    val NONCE_HELD: String get() = AppText(R.string.unsent_nonce_held)

    fun failure(e: Throwable): String = when (e) {
        is CoreFailure.SignedTxMismatch -> AppText(R.string.unsent_mismatch)
        is CoreFailure.FeeTooHigh -> AppText(R.string.unsent_fee_too_high)
        is CoreFailure.UnknownToken -> AppText(R.string.unsent_unknown_token)
        is CoreFailure.WrongChainId -> OTHER_NETWORK
        is CoreFailure.ZeroAddress -> AppText(R.string.unsent_zero_address)
        is CoreFailure.RecipientIsToken -> AppText(R.string.unsent_recipient_is_token)
        is CoreFailure.Encoding -> AppText(R.string.unsent_encoding, "${e.message}")
        is NonceHeldException -> NONCE_HELD
        else -> e.message?.replaceFirstChar { it.uppercase() }?.trimEnd('.')?.plus(".")?.let { AppText(R.string.unsent_with_reason, it) }
            ?: AppText(R.string.unsent_signing_failed)
    }

    fun noEthForFee(feeWei: BigInteger, ethHaveWei: BigInteger, say: (String) -> String = { it }, feeUsd: BigDecimal? = null, native: AssetId = AssetId.ETH): String =
        feeAndHave(feeWei, ethHaveWei, say, feeUsd, native)

    fun feeUsdSuffix(v: BigDecimal?): String = v?.takeIf { it.signum() > 0 }?.let { " (${feeUsd(it)})" }.orEmpty()

    fun highFee(feeWei: BigInteger, feeUsd: BigDecimal?, native: AssetId = AssetId.ETH): String = AppText(R.string.fee_high, FeeTiers.evm6(feeWei, native), feeUsdSuffix(feeUsd))

    fun feeLine(feeWei: BigInteger, asset: AssetId, feeUsd: BigDecimal?, priceFrom: String?): String {
        val eth = FeeTiers.evm6(feeWei, if (asset.chain == AssetId.BNB.chain) AssetId.BNB else AssetId.ETH)
        val native = AppText(if (feeWei.signum() > 0 && feeWei < FeeTiers.ETH6_FLOOR) R.string.fee_exact else R.string.fee_about, eth)
        if (feeUsd == null || feeUsd.signum() <= 0) return native
        val usd = if (isUnderCent(feeUsd)) AppText(R.string.fee_under_cent) else feeUsd(feeUsd)
        val line = AppText(R.string.fee_with_usd, native, usd)
        return if (priceFrom != null) AppText(R.string.fee_price_from, line, priceFrom) else line
    }

    fun feeUsd(v: BigDecimal): String {
        val r = v.setScale(2, RoundingMode.HALF_UP)
        return if (v.signum() > 0 && r.signum() == 0) UsdText.usd(v) else UsdText.usd(r)
    }

    private fun isUnderCent(v: BigDecimal): Boolean = v.signum() > 0 && v.setScale(2, RoundingMode.HALF_UP).signum() == 0

    private fun feeAndHave(feeWei: BigInteger, ethHaveWei: BigInteger, say: (String) -> String, feeUsd: BigDecimal?, native: AssetId): String {
        val fee = say(FeeTiers.evm6(feeWei, native)) + feeUsdSuffix(feeUsd)
        val have = say(Money.amountWithUnit(ethHaveWei, native))
        val under = feeWei.signum() > 0 && feeWei < FeeTiers.ETH6_FLOOR
        if (native == AssetId.BNB) return AppText(if (under) R.string.fee_no_bnb else R.string.fee_no_bnb_about, fee, have)
        return AppText(if (under) R.string.fee_no_eth else R.string.fee_no_eth_about, fee, have)
    }

    fun isMismatch(error: String?): Boolean = error == BroadcastGuard.MISMATCH_ERROR || (error != null && error == AppText(R.string.unsent_mismatch))
}
