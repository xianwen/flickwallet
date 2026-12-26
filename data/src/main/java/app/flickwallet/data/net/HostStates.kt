package app.flickwallet.data.net

import app.flickwallet.data.health.HostState
import app.flickwallet.data.health.HostState.Reason
import app.flickwallet.data.health.HostState.State
import app.flickwallet.data.health.Role
import app.flickwallet.data.rpc.RpcException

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
    down -> HostState(host, State.DOWN, lastReason, lastErrorAtMs, roles)
    slow && slowCounts -> HostState(host, State.SLOW, roles = roles)
    lastOkAtMs > 0 -> HostState(host, State.UP, roles = roles)
    else -> HostState(host, roles = roles)
}

fun reasonOf(e: Throwable): Reason {
    for (c in generateSequence(e) { it.cause }) when (c) {
        is NetFailure.Refused -> return if (refusal(c.status)) Reason.BLOCKED else Reason.SERVER_ERROR
        is NetFailure.Server -> return Reason.SERVER_ERROR
        is NetFailure.Timeout, is NetFailure.Unreachable -> return Reason.NO_ANSWER
        is NetFailure.TooLarge, is NetFailure.Malformed -> return Reason.UNEXPECTED
        is RpcException.Http -> return if (refusal(c.status)) Reason.BLOCKED else Reason.SERVER_ERROR
        is RpcException.Timeout, is RpcException.Network -> return Reason.NO_ANSWER
        is RpcException.WrongChain -> return Reason.WRONG_NETWORK
        is RpcException.Malformed -> return Reason.UNEXPECTED
        is java.io.IOException -> if (c !is NetFailure) return Reason.NO_ANSWER
    }
    return Reason.SERVER_ERROR
}

fun refusal(status: Int): Boolean = status == 401 || status == 403

fun errorWords(e: Throwable): String = when (e) {
    is RpcException.Http -> "HTTP ${e.status}"
    is RpcException.RateLimited -> "HTTP 429"
    is RpcException.Timeout -> "timeout"
    is RpcException.Network -> "no connection"
    is RpcException.WrongChain -> "wrong network"
    is RpcException.Malformed -> "bad response"
    else -> e.message ?: e.javaClass.simpleName
}
