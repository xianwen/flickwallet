package app.flickwallet.data.json

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.StringWriter

sealed interface JsonValue {
    data class Str(val value: String) : JsonValue
    data class Num(val raw: String) : JsonValue
    data class Bool(val value: Boolean) : JsonValue
    data object Null : JsonValue
    data class Arr(val items: List<JsonValue>) : JsonValue
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue

    val string: String get() = (this as? Str)?.value ?: throw JsonShapeException("expected a string, got $this")
    val stringOrNull: String? get() = (this as? Str)?.value
    val obj: Map<String, JsonValue> get() = (this as? Obj)?.fields ?: throw JsonShapeException("expected an object")
    val arr: List<JsonValue> get() = (this as? Arr)?.items ?: throw JsonShapeException("expected an array")
    val isNull: Boolean get() = this == Null

    operator fun get(key: String): JsonValue = obj[key] ?: Null

    companion object {
        fun read(reader: JsonReader): JsonValue = when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                val m = LinkedHashMap<String, JsonValue>()
                reader.beginObject()
                while (reader.hasNext()) m[reader.nextName()] = read(reader)
                reader.endObject()
                Obj(m)
            }
            JsonToken.BEGIN_ARRAY -> {
                val l = ArrayList<JsonValue>()
                reader.beginArray()
                while (reader.hasNext()) l += read(reader)
                reader.endArray()
                Arr(l)
            }
            JsonToken.STRING -> Str(reader.nextString())
            JsonToken.NUMBER -> Num(reader.nextString())
            JsonToken.BOOLEAN -> Bool(reader.nextBoolean())
            JsonToken.NULL -> {
                reader.nextNull()
                Null
            }
            else -> throw JsonShapeException("unexpected token ${reader.peek()}")
        }

        fun parse(text: String): JsonValue = JsonReader(java.io.StringReader(text)).use { read(it) }

        fun write(w: JsonWriter, v: JsonValue) {
            when (v) {
                is Str -> w.value(v.value)
                is Num -> w.value(v.raw.toBigDecimal())
                is Bool -> w.value(v.value)
                Null -> w.nullValue()
                is Arr -> {
                    w.beginArray()
                    v.items.forEach { write(w, it) }
                    w.endArray()
                }
                is Obj -> {
                    w.beginObject()
                    v.fields.forEach { (k, x) ->
                        w.name(k)
                        write(w, x)
                    }
                    w.endObject()
                }
            }
        }

        fun toJson(v: JsonValue): String {
            val wrap = v !is Obj && v !is Arr
            val text = StringWriter().also { sw -> JsonWriter(sw).use { write(it, if (wrap) Arr(listOf(v)) else v) } }.toString()
            return if (wrap) text.substring(1, text.length - 1) else text
        }
    }
}

class JsonShapeException(message: String) : Exception(message)

fun jStr(s: String) = JsonValue.Str(s)
fun jArr(vararg items: JsonValue) = JsonValue.Arr(items.toList())
fun jObj(vararg fields: Pair<String, JsonValue>) = JsonValue.Obj(linkedMapOf(*fields))
fun jBool(b: Boolean) = JsonValue.Bool(b)
