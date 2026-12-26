package app.flickwallet.model

import kotlinx.coroutines.CoroutineScope
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.chain.ChainRegistry

import app.flickwallet.data.sync.PassRegistration
class RefreshFlights(scope: CoroutineScope) {
    internal val requests = PassRegistration<ChainRegistry.Registration>(scope)
    val active get() = requests.active
    fun inFlight(id: Long) = requests.inFlight(id)

    internal class Tap private constructor(val registered: ChainRegistry.Registration) {
        val intent get() = registered

        companion object {
            fun reserve(owner: RefreshFlights, id: Long, clock: Clock, bound: Long, registry: ChainRegistry) =
                owner.requests.reserve(id) { registry.reserveTap(id, clock, bound) }?.let(::Tap)
        }
    }

    internal fun accept(id: Long, clock: Clock, bound: Long, registry: ChainRegistry) =
        Tap.reserve(this, id, clock, bound, registry)

    internal fun owns(id: Long, tap: Tap) = requests.owns(id, tap.registered)
    internal fun forget(id: Long) = requests.forget(id)
}
