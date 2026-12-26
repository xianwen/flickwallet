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
object SendText {
    const val NO_FEE = "Couldn't get the fee"

    const val TRANSACTION_FEE = "Transaction fee"

    const val FEE_PAID = "Fee"
    const val ESTIMATED_FEE = "Estimated fee"

    const val SELF_SEND = "Your own address. You only pay the fee."

    const val FEE_OVER_LIMIT = "Fee above safety limit. Try later."

    const val STILL_SENDING = "Still sending. May already be sent."
    const val OFFLINE = "Offline"

    fun promptTitle(amount: BigInteger, asset: AssetId, to: String): String =
        "Send ${Money.reviewWithUnit(amount, asset)} to the address ending ${to.takeLast(4)}"

    fun padLine(amount: BigInteger, asset: AssetId, to: String): String = "${Money.reviewWithUnit(amount, asset)} to …${to.takeLast(4)}"

    const val CLOSED = "Nothing was sent. This send was closed."
    const val OTHER_WALLET = "Nothing was sent. Another wallet is open now."
    const val CHANGED = "Nothing was sent. The details changed. Check them and send again."
    const val OTHER_NETWORK = "Nothing was sent. The transaction was for another network."

    fun nothingSent(why: NothingSentReason, error: Throwable?): String? = when (why) {
        NothingSentReason.CLOSED -> CLOSED
        NothingSentReason.OTHER_WALLET -> OTHER_WALLET
        NothingSentReason.CHANGED,
        NothingSentReason.EXPIRED -> CHANGED
        NothingSentReason.OTHER_NETWORK -> OTHER_NETWORK
        NothingSentReason.FAILED -> error?.let(::failure)
        NothingSentReason.CANCELLED,
        NothingSentReason.KEY_INVALIDATED -> null
    }

    const val NONCE_HELD = "Nothing was sent. An earlier send is waiting again. Check the new fee and send."

    fun failure(e: Throwable): String = when (e) {
        is CoreFailure.SignedTxMismatch -> BroadcastGuard.MISMATCH_ERROR
        is CoreFailure.FeeTooHigh -> "Nothing was sent. The network fee is above Flick Wallet's safety limit."
        is CoreFailure.UnknownToken -> "Nothing was sent. This token is not one Flick Wallet sends on this network."
        is CoreFailure.WrongChainId -> "Nothing was sent. The transaction was for another network."
        is CoreFailure.ZeroAddress -> "Nothing was sent. The recipient is the zero address."
        is CoreFailure.RecipientIsToken -> "Nothing was sent. The recipient is a token contract. Tokens sent there are lost."
        is CoreFailure.Encoding -> "Nothing was sent. The transaction could not be built (${e.message})."
        is NonceHeldException -> NONCE_HELD
        else -> "Nothing was sent. " + (e.message?.replaceFirstChar { it.uppercase() }?.trimEnd('.')?.plus(".") ?: "Signing failed.")
    }

    fun noEthForFee(feeWei: BigInteger, ethHaveWei: BigInteger, say: (String) -> String = { it }, feeUsd: BigDecimal? = null): String =
        "Not enough ETH. " + feeAndHave(feeWei, ethHaveWei, say, ", you have ", feeUsd)

    fun feeUsdSuffix(v: BigDecimal?): String = v?.takeIf { it.signum() > 0 }?.let { " (${feeUsd(it)})" }.orEmpty()

    fun highFee(feeWei: BigInteger, feeUsd: BigDecimal?): String = "Fee ${FeeTiers.eth6(feeWei)}${feeUsdSuffix(feeUsd)} is high. Check it."

    fun feeLine(feeWei: BigInteger, asset: AssetId, feeUsd: BigDecimal?, priceFrom: String?): String {
        val eth = FeeTiers.eth6(feeWei)
        val native = "Fee " + (if (feeWei.signum() > 0 && feeWei < FeeTiers.ETH6_FLOOR) eth else "about $eth")
        if (feeUsd == null || feeUsd.signum() <= 0) return native
        val usd = if (isUnderCent(feeUsd)) "under $0.01" else feeUsd(feeUsd)
        return "$native ($usd)" + (if (priceFrom != null) ", price from $priceFrom" else "")
    }

    fun feeUsd(v: BigDecimal): String {
        val r = v.setScale(2, RoundingMode.HALF_UP)
        return if (v.signum() > 0 && r.signum() == 0) Money.usd(v) else Money.usd(r)
    }

    private fun isUnderCent(v: BigDecimal): Boolean = v.signum() > 0 && v.setScale(2, RoundingMode.HALF_UP).signum() == 0

    private fun feeAndHave(feeWei: BigInteger, ethHaveWei: BigInteger, say: (String) -> String, join: String, feeUsd: BigDecimal?): String {
        val fee = say(FeeTiers.eth6(feeWei)) + feeUsdSuffix(feeUsd)
        val have = say(Money.ethHave(ethHaveWei))
        val under = feeWei.signum() > 0 && feeWei < FeeTiers.ETH6_FLOOR
        return if (under) "Fee $fee$join$have." else "Fee about $fee$join$have."
    }

    fun isMismatch(error: String?): Boolean = error == BroadcastGuard.MISMATCH_ERROR
}
