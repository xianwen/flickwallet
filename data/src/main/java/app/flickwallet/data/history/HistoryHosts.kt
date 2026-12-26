package app.flickwallet.data.history

import app.flickwallet.data.health.HostState
import app.flickwallet.data.net.HostCaps
import app.flickwallet.data.net.HostLimiter
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.rpc.Http
import okhttp3.OkHttpClient
import app.flickwallet.data.protocol.EthProfile

class HistoryHostConfig(val url: String, val api: HistoryApi, val caps: HostCaps, val id: String = api.id) {
    companion object {
        fun blockscout(url: String) = HistoryHostConfig(url, BlockscoutApi, HostCaps(pauseMs = EthProfile.PAGE_PAUSE_MS))

        fun routescan(url: String) = HistoryHostConfig(url, RoutescanApi, HostCaps(pauseMs = ROUTESCAN_PAUSE_MS))

        const val ROUTESCAN_PAUSE_MS = 600L
    }
}

class HistoryHost(val id: String, val client: HistoryClient, val api: HistoryApi) {
    val gate: HostGate get() = client.gate
    val host: String get() = client.host

    fun state(): HostState = gate.hostState(host)
}

class HistoryHosts(val all: List<HistoryHost>) {
    init {
        require(all.isNotEmpty()) { "a network has at least one history host" }
    }

    fun current(): HistoryHost = all.firstOrNull(::usable) ?: all.first()

    private fun usable(h: HistoryHost) = !h.state().down && h.gate.limiter.holdWhy != HostLimiter.Hold.REFUSED

    fun hostStates(): List<HostState> = all.map { it.state() }

    companion object {
        fun of(configs: List<HistoryHostConfig>, clock: Clock = Clock.System, http: OkHttpClient = Http.client) = HistoryHosts(
            configs.map { c -> HistoryHost(c.id, HistoryClient(c.url, http, clock = clock, gate = HostGate(clock, c.caps)), c.api) },
        )

        fun single(client: HistoryClient, api: HistoryApi = BlockscoutApi) = HistoryHosts(listOf(HistoryHost(api.id, client, api)))
    }
}
