package app.flickwallet.data.send

import java.math.BigInteger
import app.flickwallet.core.ChainKind
import app.flickwallet.core.CorePlan
import app.flickwallet.core.Network
import app.flickwallet.core.Signed
import app.flickwallet.data.model.AssetId

interface SendPlan {
    val chain: ChainKind
    val network: Network
    val walletId: Long
    val accountIndex: Int
    val from: String
    val to: String
    val asset: AssetId
    val amount: BigInteger
    val fee: BigInteger
    val validity: Validity

    val replaces: String?

    fun core(): CorePlan
}

sealed interface Validity {
    data object Open : Validity

    data class UntilMs(val wallMs: Long) : Validity

    data class UntilHeight(val height: Long) : Validity
}

sealed interface PlanResult<out P : SendPlan> {
    data class Ok<P : SendPlan>(val plan: P) : PlanResult<P>

    data class Refused(
        val refusal: SendRefusal,
        val cause: Throwable? = null,
        val setupCost: BigInteger? = null,
        val retryable: Boolean = false,
    ) : PlanResult<Nothing> {
        constructor(reason: String, cause: Throwable? = null, setupCost: BigInteger? = null, retryable: Boolean = false) :
            this(SendRefusal.AsGiven(reason), cause, setupCost, retryable)

        val reason: String get() = (refusal as? SendRefusal.AsGiven)?.text ?: refusal.toString()
    }
}

enum class NothingSentReason {
    CHANGED,

    CLOSED,

    OTHER_WALLET,

    OTHER_NETWORK,

    CANCELLED,

    KEY_INVALIDATED,

    EXPIRED,

    FAILED,

    WATCH_ONLY,
}

sealed interface SignOutcome<out P : SendPlan> {
    data class NothingSent(val why: NothingSentReason, val error: Throwable? = null) : SignOutcome<Nothing>

    class Stored<P : SendPlan>(val plan: P, val signed: Signed, val cancelled: kotlin.coroutines.cancellation.CancellationException? = null) : SignOutcome<P>
}
