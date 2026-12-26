package app.flickwallet.data.live

import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import app.flickwallet.data.eth.EthParse
import app.flickwallet.data.eth.Head
import app.flickwallet.data.eth.TransferEvent
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.json.jStr
import app.flickwallet.data.model.EndpointConfig
import app.flickwallet.data.rpc.Backoff
import app.flickwallet.data.rpc.RpcCall
import app.flickwallet.data.rpc.RpcCodec
import okhttp3.OkHttpClient
import app.flickwallet.data.net.StreamExchange
import app.flickwallet.data.net.StreamRequest
import app.flickwallet.data.rpc.Clock
import app.flickwallet.sync.provider.Attempt
import app.flickwallet.sync.provider.StreamProvider
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

import app.flickwallet.data.eth.SourceCatalog
import app.flickwallet.data.rpc.Http
sealed interface WsEvent {
    val sourceVersion get() = SourceCatalog.VERSION

    data class Subscribed(val endpointId: String) : WsEvent
    data class NewHead(val head: Head) : WsEvent
    data class Transfer(val event: TransferEvent) : WsEvent
    data class Closed(val endpointId: String, val reason: String) : WsEvent

    data object Unavailable : WsEvent
}

class WsSession(
    private val endpoints: () -> List<EndpointConfig>,
    @Volatile private var filters: List<JsonValue>,
    private val client: OkHttpClient = Http.client,
    private val scope: CoroutineScope,
    random: Random = Random.Default,
    private val retryAllMs: Long = 60_000,
    private val backoff: Backoff = Backoff.reconnect(random),
    private val subscribeTimeoutMs: Long = 10_000,
    private val headsTimeoutMs: Long = 60_000,
    private val minHealthyMs: Long = 30_000,
) {
    private val _events = MutableSharedFlow<WsEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<WsEvent> = _events

    private val _connectedTo = MutableStateFlow<String?>(null)

    val connectedTo: StateFlow<String?> = _connectedTo

    private var loop: Job? = null
    @Volatile private var socket: StreamExchange? = null
    private val ids = AtomicLong(100)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonValue?>>()
    private val invalidFrames = AtomicLong()

    internal val invalidFrameCount: Long get() = invalidFrames.get()

    @Volatile private var frames: Channel<String?>? = null

    fun setFilters(next: List<JsonValue>) {
        filters = next
        frames?.trySend(RESUBSCRIBE)
    }

    fun start() {
        if (loop?.isActive == true) return
        loop = scope.launch { run() }
    }

    fun stop() {
        loop?.cancel()
        loop = null
        socket?.close(1000, "background")
        socket = null
        _connectedTo.value = null
    }

    suspend fun request(call: RpcCall, timeoutMs: Long = 2_000): JsonValue? {
        val ws = socket ?: return null
        if (_connectedTo.value == null) return null
        val id = ids.getAndIncrement()
        val d = CompletableDeferred<JsonValue?>()
        pending[id] = d
        try {
            if (!ws.send(RpcCodec.encodeOne(call, id))) return null
            return withTimeoutOrNull(timeoutMs) { d.await() }
        } finally {
            pending.remove(id)
        }
    }

    private fun sampleNanos() = Clock.System.monoNs()

    private val provider = StreamProvider(
        endpoints, { it.wsUrl != null }, ::sampleNanos, minHealthyMs, retryAllMs, backoff,
    )

    private suspend fun run() = provider.run(scope, { _events.emit(WsEvent.Unavailable) }, ::connectOnce)

    private suspend fun connectOnce(attempt: Attempt<EndpointConfig>): Boolean {
        val ep = attempt.peer
        val frames = Channel<String?>(Channel.UNLIMITED)
        this.frames = frames
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                frames.trySend(OPEN)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                frames.trySend(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                frames.close()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                frames.close()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                frames.close()
            }
        }
        val query = StreamRequest(Request.Builder().url(ep.wsUrl!!).build(), listener)
        val ws = StreamExchange.connect(client, attempt.dispatch(ep, query))
        socket = ws
        val subIds = HashMap<Long, String>()
        val kinds = HashMap<String, String>()
        var subscribed = false
        var resubscribeLater = false
        try {
            var startedMs = System.nanoTime() / 1_000_000
            var lastHeadMs = startedMs
            pump@ while (true) {
                val nowMs = System.nanoTime() / 1_000_000
                val waitMs = if (!subscribed) subscribeTimeoutMs - (nowMs - startedMs) else headsTimeoutMs - (nowMs - lastHeadMs)
                if (waitMs <= 0) {
                    ws.close(1000, if (subscribed) "no heads" else "subscribe timeout")
                    break
                }
                val received = withTimeoutOrNull(waitMs) { frames.receiveCatching() } ?: continue
                val frame = received.getOrNull() ?: break
                if (frame == RESUBSCRIBE) {
                    if (!subscribed) {
                        resubscribeLater = true
                        continue
                    }
                    kinds.entries.removeAll { (subId, kind) ->
                        (kind != "heads").also { logs -> if (logs) ws.send(RpcCodec.encodeOne(RpcCall("eth_unsubscribe", listOf(jStr(subId))), ids.getAndIncrement())) }
                    }
                    subscribed = false
                    startedMs = System.nanoTime() / 1_000_000
                    lastHeadMs = startedMs
                    filters.forEachIndexed { i, f ->
                        val id = ids.getAndIncrement()
                        subIds[id] = "logs$i"
                        ws.send(RpcCodec.encodeOne(RpcCall("eth_subscribe", listOf(jStr("logs"), f)), id))
                    }
                    continue
                }
                if (frame == OPEN) {
                    val requests = listOf("heads" to RpcCall("eth_subscribe", listOf(jStr("newHeads")))) +
                        filters.mapIndexed { i, f -> "logs$i" to RpcCall("eth_subscribe", listOf(jStr("logs"), f)) }
                    requests.forEach { (kind, call) ->
                        val id = ids.getAndIncrement()
                        subIds[id] = kind
                        ws.send(RpcCodec.encodeOne(call, id))
                    }
                    continue
                }
                val value = try {
                    JsonValue.parse(frame)
                } catch (_: Exception) {
                    ignoredFrame("malformed JSON")
                    continue
                }
                val messages = when (value) {
                    is JsonValue.Obj -> listOf(value)
                    is JsonValue.Arr -> {
                        if (value.items.isEmpty()) ignoredFrame("empty batch")
                        value.items.mapNotNull {
                            (it as? JsonValue.Obj).also { obj -> if (obj == null) ignoredFrame("non-object batch item") }
                        }
                    }
                    else -> {
                        ignoredFrame("non-object message")
                        emptyList()
                    }
                }
                messageLoop@ for (msg in messages) {
                    try {
                        if (msg.fields["method"]?.stringOrNull == "eth_subscription") {
                            val params = msg["params"]
                            when (kinds[params["subscription"].stringOrNull]) {
                                "heads" -> runCatching { EthParse.head(params["result"]) }.getOrNull()?.let {
                                    lastHeadMs = System.nanoTime() / 1_000_000
                                    _events.emit(WsEvent.NewHead(it))
                                }
                                null -> Unit
                                else -> EthParse.transfer(params["result"])?.let { _events.emit(WsEvent.Transfer(it)) }
                            }
                            continue@messageLoop
                        }
                        val id = (msg["id"] as? JsonValue.Num)?.raw?.toLongOrNull() ?: continue@messageLoop
                        val kind = subIds.remove(id)
                        if (kind != null) {
                            val subId = msg["result"].stringOrNull
                            if (subId == null) {
                                ws.close(1000, "subscribe refused")
                                break@pump
                            }
                            kinds[subId] = kind
                            if (kinds.size == 1 + filters.size && !subscribed) {
                                subscribed = true
                                lastHeadMs = System.nanoTime() / 1_000_000
                                _connectedTo.value = ep.id
                                _events.emit(WsEvent.Subscribed(ep.id))
                                if (resubscribeLater) {
                                    resubscribeLater = false
                                    frames.trySend(RESUBSCRIBE)
                                }
                            }
                        } else {
                            pending[id]?.complete(if (msg["error"].isNull) msg["result"] else null)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        ignoredFrame("invalid JSON-RPC object")
                    }
                }
            }
        } finally {
            if (this.frames === frames) this.frames = null
            ws.cancel()
            if (socket === ws) socket = null
            _connectedTo.value = null
            pending.values.forEach { it.complete(null) }
            _events.tryEmit(WsEvent.Closed(ep.id, if (subscribed) "closed" else "connect failed"))
        }
        return subscribed
    }

    private fun ignoredFrame(reason: String) {
        val count = invalidFrames.incrementAndGet()
        Log.w(TAG, "Ignored WebSocket frame: $reason (count=$count)")
    }

    private companion object {
        const val TAG = "FlickWs"
        const val OPEN = "\u0000open"
        const val RESUBSCRIBE = "\u0000resubscribe"
    }
}
