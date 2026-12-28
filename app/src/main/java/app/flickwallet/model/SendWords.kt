package app.flickwallet.model

import app.flickwallet.R
import app.flickwallet.data.chain.tron.TronRefusal
import app.flickwallet.data.format.RejectText
import app.flickwallet.data.send.BroadcastGuard

object SendWords {
    private val exact: Map<String, Int> = mapOf(
        BroadcastGuard.MISMATCH_ERROR to R.string.unsent_mismatch,
        TronRefusal.NOT_ENOUGH_TRX to R.string.tron_not_enough_trx,
        TronRefusal.NOT_ENOUGH_TRX_FOR_FEE to R.string.tron_not_enough_trx_fee,
        TronRefusal.NOT_ENOUGH_USDT to R.string.tron_not_enough_usdt,
        TronRefusal.FEE_TOO_HIGH to R.string.tron_fee_too_high,
        TronRefusal.TO_SELF to R.string.send_own_cant_send,
        TronRefusal.NO_ESTIMATE to R.string.tron_no_estimate,
        "This account cannot send on Solana." to R.string.sol_cannot_send,
        "This is not a Solana address." to R.string.recipient_sol_not,
        "Not enough SOL for this amount and the fee." to R.string.sol_not_enough_amount_fee,
        "Not enough SOL for the fee." to R.string.sol_not_enough_fee,
        "Not enough SOL for account setup." to R.string.sol_not_enough_setup,
        "Transfer unavailable." to R.string.sol_transfer_unavailable,
        "Refresh fee." to R.string.sol_refresh_fee,
    )

    private val patterns: List<Pair<Regex, Int>> = listOf(
        Regex("""Not enough SOL\. (.+) must stay\.""") to R.string.sol_must_stay,
        Regex("""Your (\S+) account is frozen\.""") to R.string.sol_frozen_own,
        Regex("""Recipient’s (\S+) account is frozen\.""") to R.string.sol_frozen_recipient,
        Regex("""Invalid (\S+) account\.""") to R.string.sol_invalid_account,
        Regex("""Not enough (\S+)\.""") to R.string.sol_not_enough,
        Regex("""A new address needs at least (.+)\.""") to R.string.sol_new_address_min,
        Regex("""Leave (.+) or use Max\.""") to R.string.sol_leave,
        Regex("""(\S+) is not on this network\.?""") to R.string.send_token_not_on_network,
    )

    fun of(english: String?): String? {
        if (english == null) return null
        exact[english]?.let { return AppText(it) }
        for ((re, id) in patterns) re.matchEntire(english)?.let { return AppText(id, it.groupValues[1]) }
        return english
    }

    fun knows(english: String): Boolean = english in exact || patterns.any { it.first.matches(english) }

    fun rejectReason(message: String?): String = AppText(
        when (RejectText.kind(message)) {
            RejectText.Kind.FEE -> R.string.reject_fee
            RejectText.Kind.NONCE -> R.string.reject_nonce
            RejectText.Kind.FUNDS -> R.string.reject_funds
            RejectText.Kind.OTHER -> R.string.reject_other
        },
    )

    fun rejectShort(message: String?): String = AppText(
        when (RejectText.kind(message)) {
            RejectText.Kind.FEE -> R.string.reject_short_fee
            RejectText.Kind.NONCE -> R.string.reject_short_nonce
            RejectText.Kind.FUNDS -> R.string.reject_short_funds
            RejectText.Kind.OTHER -> R.string.reject_short_other
        },
    )
}
