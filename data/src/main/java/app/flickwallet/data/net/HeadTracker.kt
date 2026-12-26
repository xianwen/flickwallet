package app.flickwallet.data.net

import app.flickwallet.data.rpc.Clock

import app.flickwallet.data.chain.tron.TronProviders
import app.flickwallet.sync.provider.HeightWindow
class HeadTracker(
    maxAhead: Long,
    blockMs: Long,
    clock: Clock,
    private val health: (providerId: String) -> ProviderHealth? = { null },
    private val acceptAll: Boolean = false,
    elapsedGrowth: Boolean = false,
) : HeightWindow(maxAhead, blockMs, clock, elapsedGrowth) {
    internal fun correctAfterRollback(proof: TronProviders.Correction) =
        proof.applyTo(this)

    fun offer(providerId: String, height: Long): Boolean {
        synchronized(this) {
            if (!advance(height, acceptAll)) {
                health(providerId)?.onRefused("head $height ahead of the network")
                return false
            }
        }
        val top = bestHeight ?: return true
        health(providerId)?.noteHeadLag((top - height).coerceAtLeast(0))
        return true
    }
}
