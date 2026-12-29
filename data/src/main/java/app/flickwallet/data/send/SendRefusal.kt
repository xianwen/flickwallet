package app.flickwallet.data.send

import app.flickwallet.data.model.AssetId
import java.math.BigInteger

sealed interface SendRefusal {
    enum class Rejected : SendRefusal { FEE, NONCE, FUNDS, OTHER }

    data object SignedMismatch : SendRefusal

    data class NotOnNetwork(val asset: AssetId) : SendRefusal

    data object InvalidAmount : SendRefusal

    data class WouldRevert(val nodeMessage: String?) : SendRefusal

    data object NoBitcoinKey : SendRefusal

    data class AsGiven(val text: String) : SendRefusal

    enum class Tron : SendRefusal { NOT_ENOUGH_TRX, NOT_ENOUGH_TRX_FOR_FEE, NOT_ENOUGH_USDT, FEE_TOO_HIGH, TO_SELF, NO_ESTIMATE }

    sealed interface Solana : SendRefusal {
        data object CannotSend : Solana
        data object NotASolanaAddress : Solana
        data class FrozenOwn(val asset: AssetId) : Solana
        data class FrozenRecipient(val asset: AssetId) : Solana
        data class InvalidAccount(val asset: AssetId) : Solana
        data class NotEnough(val asset: AssetId) : Solana
        data object NotEnoughSolForAmountAndFee : Solana
        data object NotEnoughSolForFee : Solana
        data object NotEnoughSolForSetup : Solana
        data class NewAddressMinimum(val lamports: BigInteger) : Solana
        data class Leave(val lamports: BigInteger) : Solana
        data class MustStay(val lamports: BigInteger) : Solana
        data object TransferUnavailable : Solana
        data object RefreshFee : Solana
    }
}
