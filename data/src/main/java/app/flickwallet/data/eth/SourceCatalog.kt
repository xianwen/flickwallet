package app.flickwallet.data.eth

import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.net.HttpCall
import app.flickwallet.data.protocol.EthProfile
import app.flickwallet.data.rpc.OkHttpTransport

internal object SourceCatalog {
    const val VERSION = 1

    class Query(
        val chainId: Long, val route: String, val origin: String, val method: String,
        val contracts: String, val group: Int?, val range: Long?, val bytes: Long?,
        val terminal: String, val overflow: String, val minimumPauseMs: Long?,
    ) {
        val version = VERSION
        val recentBlocks = EthProfile.MAX_BEHIND
        val recentPages = if (route == "index") 10 else null
        val canCertifyAbsence = false
        val retention: Long? = null
        val pageSize: Int? = null
        val ordering: String? = null
        val tieRule: String? = null
        val branch: String? = null
        val ancestry: String? = null
        val lagWitness: String? = null
        val noSilentTruncation = false
        val retry = "host hold and operation backoff"
        val reconciliationMs = 15 * 60_000L
    }

    private val methods = listOf(
        "eth_chainId", "eth_blockNumber", "eth_getBlockByNumber", "eth_getCode",
        "eth_getTransactionCount", "eth_getTransactionByHash", "eth_getTransactionReceipt",
        "eth_call", "eth_estimateGas", "eth_feeHistory", "eth_getLogs", "eth_sendRawTransaction",
    )

    fun configured(net: EthNetwork): List<Query> = buildList {
        val tokens = net.tokens.mapNotNull(net::tokenContract)
        val contracts = (tokens + listOfNotNull(EthNetwork.MULTICALL3, net.ethUsdFeed, net.btcUsdFeed)).joinToString(",")
        for (endpoint in net.defaultEndpoints) {
            for (method in methods) {
                add(Query(net.chainId, endpoint.id, endpoint.httpUrl, method, contracts, endpoint.maxBatch,
                    endpoint.logsRange.takeIf { method == "eth_getLogs" }, OkHttpTransport.MAX_BYTES,
                    "response by request id", "range or result limit, refusal, transport cap", null))
            }
            val socket = endpoint.wsUrl ?: continue
            for (method in listOf("eth_subscribe:newHeads", "eth_subscribe:logs", "eth_unsubscribe", "eth_call")) {
                add(Query(net.chainId, endpoint.id, socket, method, contracts, 1, null, null,
                    "individual frame", "close or missing acknowledgement", null))
            }
        }
        val pages = listOf("transactions", "internal-transactions", "counters", "blocks") +
            tokens.map { "token-transfers:$it" }
        for (host in net.historyHosts) for (method in pages) {
            add(Query(net.chainId, "index", host.url, method, contracts, null, null,
                HttpCall.DEFAULT_MAX_BYTES, if (method == "counters" || method == "blocks") "sample"
                else "next page absent, completeness unknown", "transport cap", host.caps.pauseMs))
        }
    }
}
