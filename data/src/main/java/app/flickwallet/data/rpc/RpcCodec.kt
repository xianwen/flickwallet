package app.flickwallet.data.rpc

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import app.flickwallet.data.json.JsonShapeException
import app.flickwallet.data.json.JsonValue

data class RpcCall(val method: String, val params: List<JsonValue> = emptyList())

sealed interface RpcResult {
    data class Ok(val value: JsonValue) : RpcResult
    data class Err(val code: Long, val message: String) : RpcResult
}

fun RpcResult.valueOrThrow(): JsonValue = when (this) {
    is RpcResult.Ok -> value
    is RpcResult.Err -> throw RpcException.Rpc(code, message)
}

object RpcCodec {
    fun encode(calls: List<RpcCall>, firstId: Long, batch: Boolean): ByteArray {
        val out = ByteArrayOutputStream(64 + calls.size * 96)
        JsonWriter(OutputStreamWriter(out, Charsets.UTF_8)).use { w ->
            if (batch) w.beginArray()
            calls.forEachIndexed { i, c -> writeCall(w, c, firstId + i) }
            if (batch) w.endArray()
        }
        return out.toByteArray()
    }

    fun encodeOne(call: RpcCall, id: Long): String = String(encode(listOf(call), id, batch = false), Charsets.UTF_8)

    private fun writeCall(w: JsonWriter, c: RpcCall, id: Long) {
        w.beginObject()
        w.name("jsonrpc").value("2.0")
        w.name("id").value(id)
        w.name("method").value(c.method)
        w.name("params")
        w.beginArray()
        c.params.forEach { JsonValue.write(w, it) }
        w.endArray()
        w.endObject()
    }

    fun decode(input: InputStream): Map<Long, RpcResult> {
        val out = HashMap<Long, RpcResult>()
        JsonReader(InputStreamReader(input, Charsets.UTF_8)).use { r ->
            when (r.peek()) {
                JsonToken.BEGIN_ARRAY -> {
                    r.beginArray()
                    while (r.hasNext()) readItem(r, out)
                    r.endArray()
                }
                JsonToken.BEGIN_OBJECT -> readItem(r, out)
                else -> throw JsonShapeException("not a JSON-RPC response")
            }
        }
        return out
    }

    const val MISSING_RESULT = -1L

    fun readItem(r: JsonReader, out: MutableMap<Long, RpcResult>) {
        var id: Long? = null
        var result: JsonValue? = null
        var error: RpcResult.Err? = null
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "id" -> id = if (r.peek() == JsonToken.NULL) r.nextNull().let { null } else r.nextString().toLongOrNull()
                "result" -> result = JsonValue.read(r)
                "error" -> error = readError(JsonValue.read(r))
                else -> r.skipValue()
            }
        }
        r.endObject()
        if (id == null) {
            if (error != null) throw RpcException.Rpc(error.code, error.message)
            throw JsonShapeException("response without id")
        }
        out[id] = error ?: result?.let { RpcResult.Ok(it) } ?: RpcResult.Err(MISSING_RESULT, "missing result")
    }

    private fun readError(v: JsonValue): RpcResult.Err {
        val o = v.obj
        val code = (o["code"] as? JsonValue.Num)?.raw?.toLongOrNull() ?: 0L
        val message = o["message"]?.stringOrNull ?: ""
        return RpcResult.Err(code, message)
    }
}

sealed class RpcException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Rpc(val code: Long, val rpcMessage: String) : RpcException("rpc error $code: $rpcMessage")
    class Http(val status: Int) : RpcException("HTTP $status")
    class RateLimited(val retryAfterMs: Long?) : RpcException("rate limited")

    class WindowFull(val waitMs: Long) : RpcException("window full")
    class Network(cause: Throwable) : RpcException("network: ${cause.javaClass.simpleName}", cause)
    class Timeout : RpcException("timeout")
    class Malformed(cause: Throwable) : RpcException("malformed response", cause)
    class WrongChain(val chainId: Long) : RpcException("wrong chain $chainId")

    class AllBackingOff(val nextTryAtMs: Long) : RpcException("every endpoint is backing off")

    class AllFailed(val last: Throwable?) : RpcException("every endpoint failed", last)
    class Finality(val kind: String, val safeReason: String) : RpcException("$kind: $safeReason")
}
