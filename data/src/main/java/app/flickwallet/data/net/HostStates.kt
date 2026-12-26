package app.flickwallet.data.net

import app.flickwallet.data.health.HostState
import app.flickwallet.data.health.HostState.Reason
import app.flickwallet.data.health.HostState.State
import app.flickwallet.data.health.Role

fun ProviderHealth.hostState(
    host: String,
    roles: Set<Role> = HostState.READ,
    limited: Boolean = false,
    wrongNetwork: Boolean = false,
    slowCounts: Boolean = true,
): HostState = when {
    wrongNetwork -> HostState(host, State.DOWN, Reason.WRONG_NETWORK, lastErrorAtMs, roles)
    limited -> HostState(host, State.RATE_LIMITED, roles = roles)
    headLag > ProviderHealth.LAG_LIMIT -> HostState(host, State.DOWN, Reason.BEHIND, lastErrorAtMs, roles)
    down -> HostState(host, State.DOWN, Reason.of(lastError), lastErrorAtMs, roles)
    slow && slowCounts -> HostState(host, State.SLOW, roles = roles)
    lastOkAtMs > 0 -> HostState(host, State.UP, roles = roles)
    else -> HostState(host, roles = roles)
}
