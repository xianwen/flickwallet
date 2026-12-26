package app.flickwallet.data.send

import app.flickwallet.core.ChainKind
import app.flickwallet.core.Signed
import app.flickwallet.core.WalletSecret
import app.flickwallet.data.rpc.BroadcastResult

interface SendAdapter<P : SendPlan> {
    val chain: ChainKind

    fun knownHead(): Long? = null

    fun stillValid(plan: P, nowMs: Long): Boolean = when (val v = plan.validity) {
        Validity.Open -> true
        is Validity.UntilMs -> nowMs < v.wallMs
        is Validity.UntilHeight -> knownHead().let { it == null || it < v.height }
    }

    suspend fun signAndStore(secret: WalletSecret, plan: P, nowMs: Long): Signed

    suspend fun verify(id: String, signed: Signed?, nowMs: Long): CheckedTx?

    suspend fun broadcast(tx: CheckedTx, plan: P?, nowMs: Long): BroadcastResult
}
