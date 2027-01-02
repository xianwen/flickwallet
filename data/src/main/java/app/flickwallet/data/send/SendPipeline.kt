package app.flickwallet.data.send

import app.flickwallet.data.rpc.Clock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import app.flickwallet.core.CoreFailure
import app.flickwallet.core.Network
import app.flickwallet.core.Signed
import app.flickwallet.core.WalletSecret
import app.flickwallet.core.security.VaultException
import app.flickwallet.data.rpc.BroadcastResult
import kotlin.coroutines.cancellation.CancellationException

interface SendKeys {
    fun watchOnly(): Boolean = false

    fun check()

    fun open(unlocked: AutoCloseable): WalletSecret

    fun invalidated()
}

fun interface SessionGuard<P : SendPlan> {
    fun changed(reviewed: P): NothingSentReason?
}

internal class PlanExpired : Exception()

class SendPipeline<P : SendPlan>(
    private val adapter: SendAdapter<P>,
    private val keys: SendKeys,
    private val authorize: suspend (title: String) -> AutoCloseable?,
    private val session: SessionGuard<P>,
    private val network: Network,
    private val signer: CoroutineDispatcher,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = Clock.System::nowMs,
    private val afterSign: (WalletSecret) -> Unit = {},
) {
    suspend fun sign(reviewed: P, title: String): SignOutcome<P> {
        if (reviewed.network != network) return SignOutcome.NothingSent(NothingSentReason.OTHER_NETWORK)
        session.changed(reviewed)?.let { return SignOutcome.NothingSent(it) }
        try {
            if (keys.watchOnly()) return SignOutcome.NothingSent(NothingSentReason.WATCH_ONLY)
            withContext(io) { keys.check() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: VaultException.KeyInvalidated) {
            keys.invalidated()
            return SignOutcome.NothingSent(NothingSentReason.KEY_INVALIDATED)
        } catch (e: Exception) {
            return SignOutcome.NothingSent(NothingSentReason.FAILED, e)
        }
        val unlocked = authorize(title) ?: return SignOutcome.NothingSent(NothingSentReason.CANCELLED)
        session.changed(reviewed)?.let { unlocked.close(); return SignOutcome.NothingSent(it) }
        if (!adapter.stillValid(reviewed, now())) return SignOutcome.NothingSent(NothingSentReason.EXPIRED).also { unlocked.close() }
        var signed: Signed? = null
        try {
            withContext(NonCancellable + signer) {
                unlocked.use { k ->
                    keys.open(k).use { secret ->
                        signed = adapter.signAndStore(secret, reviewed, now())
                        afterSign(secret)
                    }
                }
            }
        } catch (e: CancellationException) {
            val s = signed ?: throw e
            return SignOutcome.Stored(reviewed, s, cancelled = e)
        } catch (e: Exception) {
            if (signed == null && e is PlanExpired) return SignOutcome.NothingSent(NothingSentReason.EXPIRED)
            val s = signed ?: return SignOutcome.NothingSent(NothingSentReason.FAILED, e)
            return SignOutcome.Stored(reviewed, s)
        }
        return SignOutcome.Stored(reviewed, signed!!)
    }

    suspend fun broadcast(stored: SignOutcome.Stored<P>): BroadcastResult = withContext(io) {
        val t = now()
        val tx = adapter.verify(stored.signed.id, stored.signed, t) ?: throw CoreFailure.SignedTxMismatch("row")
        adapter.broadcast(tx, stored.plan, t)
    }

    suspend fun resend(id: String): BroadcastResult? = withContext(io) {
        val t = now()
        val tx = adapter.verify(id, null, t) ?: return@withContext null
        adapter.broadcast(tx, null, t)
    }
}
