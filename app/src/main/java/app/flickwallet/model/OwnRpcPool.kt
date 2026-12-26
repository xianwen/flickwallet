package app.flickwallet.model

import app.flickwallet.core.ChainKind
import app.flickwallet.data.model.EndpointConfig
import app.flickwallet.data.rpc.EndpointState
import app.flickwallet.data.rpc.EthServerChecks
import app.flickwallet.data.rpc.ProbeResult

interface OwnRpcPool {
    val chain: ChainKind

    fun defaults(): List<EndpointConfig>

    fun replace(list: List<EndpointConfig>)

    fun states(): List<EndpointState>

    suspend fun check(url: String): EthServerChecks.Outcome

    suspend fun probe(url: String): ProbeResult

    suspend fun probeAll()

    fun wrongNetwork(chainId: Long): String
}
