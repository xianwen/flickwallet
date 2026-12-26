package app.flickwallet.data.rpc

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.json.jStr
import app.flickwallet.data.model.EndpointConfig
import app.flickwallet.data.model.EndpointKind
import app.flickwallet.data.model.Hex
import app.flickwallet.data.net.StreamExchange
import app.flickwallet.data.net.StreamRequest
import app.flickwallet.sync.provider.SetupProbe
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

data class ProbeResult(
    val chainId: Long,
    val head: Long,
    val latencyMs: Long,
    val maxBatch: Int,
    val wsHead: Boolean?,
)

class EndpointProbe(private val transport: HttpTransport, private val client: OkHttpClient = Http.client) {

    suspend fun probe(httpUrl: String, wsUrl: String?, expectedChainId: Long, wsWaitMs: Long = 20_000): ProbeResult {
        val cfg = EndpointConfig("probe", httpUrl, wsUrl, EndpointKind.ADDED, 1, 100, 100.0, 100)
        val pool = EndpointPool(listOf(cfg), transport)
        val t0 = System.nanoTime()
        val chain = Hex.quantityLong(pool.call(RpcCall("eth_chainId")).string)
        val latency = (System.nanoTime() - t0) / 1_000_000
        if (chain != expectedChainId) throw RpcException.WrongChain(chain)
        val head = Hex.quantityLong(pool.call(RpcCall("eth_blockNumber")).string)
        val maxBatch = SetupProbe.groupLimit { n -> batchWorks(cfg.copy(maxBatch = 100), n) }
        val ws = wsUrl?.let { wsDeliversHead(it, wsWaitMs) }
        return ProbeResult(chain, head, latency, maxBatch, ws)
    }

    private suspend fun batchWorks(cfg: EndpointConfig, n: Int): Boolean = runCatching {
        EndpointPool(listOf(cfg), transport).batch(List(n) { RpcCall("eth_blockNumber") }).all { it is RpcResult.Ok }
    }.getOrDefault(false)

    private suspend fun wsDeliversHead(url: String, waitMs: Long): Boolean {
        val got = CompletableDeferred<Boolean>()
        val probeClient = client.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build()
        val query = StreamRequest(
            Request.Builder().url(url).build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val msg = runCatching { JsonValue.parse(text) }.getOrNull() ?: return
                    if (msg is JsonValue.Obj && msg.fields["method"]?.stringOrNull == "eth_subscription") got.complete(true)
                    if (msg is JsonValue.Obj && !msg["error"].isNull) got.complete(false)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    got.complete(false)
                }
            },
            RpcCodec.encodeOne(RpcCall("eth_subscribe", listOf(jStr("newHeads"))), 1),
        )
        return SetupProbe.inspect(query) { grant ->
            val ws = StreamExchange.connect(probeClient, grant)
            try {
                withTimeoutOrNull(waitMs) { got.await() } ?: false
            } finally {
                ws.close(1000, null)
            }
        }
    }
}
