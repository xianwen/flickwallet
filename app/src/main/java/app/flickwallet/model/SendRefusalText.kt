package app.flickwallet.model

import app.flickwallet.R
import app.flickwallet.data.format.Money
import app.flickwallet.data.send.SendRefusal
import java.math.BigInteger

fun SendRefusal.text(): String = when (this) {
    is SendRefusal.Rejected -> AppText(
        when (this) {
            SendRefusal.Rejected.FEE -> R.string.reject_fee
            SendRefusal.Rejected.NONCE -> R.string.reject_nonce
            SendRefusal.Rejected.FUNDS -> R.string.reject_funds
            SendRefusal.Rejected.OTHER -> R.string.reject_other
        },
    )
    SendRefusal.SignedMismatch -> AppText(R.string.unsent_mismatch)
    is SendRefusal.NotOnNetwork -> AppText(R.string.send_token_not_on_network, asset.symbol)
    SendRefusal.InvalidAmount, is SendRefusal.WouldRevert -> AppText(R.string.send_would_fail)
    SendRefusal.NoBitcoinKey -> AppText(R.string.send_would_fail)
    is SendRefusal.AsGiven -> SendWords.of(text)!!
    is SendRefusal.Tron -> AppText(
        when (this) {
            SendRefusal.Tron.NOT_ENOUGH_TRX -> R.string.tron_not_enough_trx
            SendRefusal.Tron.NOT_ENOUGH_TRX_FOR_FEE -> R.string.tron_not_enough_trx_fee
            SendRefusal.Tron.NOT_ENOUGH_USDT -> R.string.tron_not_enough_usdt
            SendRefusal.Tron.FEE_TOO_HIGH -> R.string.tron_fee_too_high
            SendRefusal.Tron.TO_SELF -> R.string.send_own_cant_send
            SendRefusal.Tron.NO_ESTIMATE -> R.string.tron_no_estimate
        },
    )
    is SendRefusal.Solana -> solana()
}

fun SendRefusal.Rejected.short(): String = AppText(
    when (this) {
        SendRefusal.Rejected.FEE -> R.string.reject_short_fee
        SendRefusal.Rejected.NONCE -> R.string.reject_short_nonce
        SendRefusal.Rejected.FUNDS -> R.string.reject_short_funds
        SendRefusal.Rejected.OTHER -> R.string.reject_short_other
    },
)

private fun SendRefusal.Solana.solana(): String = when (this) {
    SendRefusal.Solana.CannotSend -> AppText(R.string.sol_cannot_send)
    SendRefusal.Solana.NotASolanaAddress -> AppText(R.string.recipient_sol_not)
    is SendRefusal.Solana.FrozenOwn -> AppText(R.string.sol_frozen_own, asset.symbol)
    is SendRefusal.Solana.FrozenRecipient -> AppText(R.string.sol_frozen_recipient, asset.symbol)
    is SendRefusal.Solana.InvalidAccount -> AppText(R.string.sol_invalid_account, asset.symbol)
    is SendRefusal.Solana.NotEnough -> AppText(R.string.sol_not_enough, asset.symbol)
    SendRefusal.Solana.NotEnoughSolForAmountAndFee -> AppText(R.string.sol_not_enough_amount_fee)
    SendRefusal.Solana.NotEnoughSolForFee -> AppText(R.string.sol_not_enough_fee)
    SendRefusal.Solana.NotEnoughSolForSetup -> AppText(R.string.sol_not_enough_setup)
    is SendRefusal.Solana.NewAddressMinimum -> AppText(R.string.sol_new_address_min, solCost(lamports))
    is SendRefusal.Solana.Leave -> AppText(R.string.sol_leave, solCost(lamports))
    is SendRefusal.Solana.MustStay -> AppText(R.string.sol_must_stay, solCost(lamports))
    SendRefusal.Solana.TransferUnavailable -> AppText(R.string.sol_transfer_unavailable)
    SendRefusal.Solana.RefreshFee -> AppText(R.string.sol_refresh_fee)
}

private fun solCost(lamports: BigInteger): String = Money.solCost(lamports).replace(" ", Money.NBSP)
