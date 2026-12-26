package app.flickwallet.data.history

import app.flickwallet.data.json.JsonValue

interface HistoryApi {
    val id: String

    val pageParams: Map<String, String>

    fun path(stream: String, account: String): String

    fun streamParams(stream: String, token: String?): Map<String, String>

    fun cursorParams(cursor: String): Map<String, String>

    fun page(stream: String, body: JsonValue): Page

    val headPath: Pair<String, Map<String, String>>

    fun head(body: JsonValue): Long?

    fun countersPath(account: String): String?

    fun total(body: JsonValue): Long?
}

class Page(val items: List<Item>, val next: String?)

class Item(
    val hash: String?,
    val index: Long?,
    val block: Long?,
    val time: String?,
    val from: String?,
    val to: String?,
    val value: String?,
    val ok: Boolean,
    val fee: String?,
    val token: String?,
)

object BlockscoutApi : HistoryApi {
    override val id = "blockscout"
    override val pageParams = emptyMap<String, String>()

    override fun path(stream: String, account: String): String = "/api/v2/addresses/$account" + when (stream) {
        HistoryStreams.TXS -> "/transactions"
        HistoryStreams.INTERNAL -> "/internal-transactions"
        else -> "/token-transfers"
    }

    override fun streamParams(stream: String, token: String?): Map<String, String> =
        if (token == null) emptyMap() else mapOf("type" to "ERC-20", "token" to token)

    override fun cursorParams(cursor: String): Map<String, String> = JsonValue.parse(cursor).obj.mapNotNull { (k, v) ->
        when (v) {
            is JsonValue.Str -> k to v.value
            is JsonValue.Num -> k to v.raw
            is JsonValue.Bool -> k to v.value.toString()
            else -> null
        }
    }.toMap()

    override fun page(stream: String, body: JsonValue): Page {
        val items = body["items"].arr.map { runCatching { item(stream, it) }.getOrDefault(EMPTY) }
        val next = body["next_page_params"]
        return Page(items, if (next.isNull) null else JsonValue.toJson(next))
    }

    private fun item(stream: String, it: JsonValue): Item = when (stream) {
        HistoryStreams.TXS -> Item(
            hash = it["hash"].stringOrNull, index = null, block = long(it["block_number"]), time = it["timestamp"].stringOrNull,
            from = address(it["from"]), to = address(it["to"]), value = it["value"].stringOrNull,
            ok = it["status"].stringOrNull == "ok", fee = at(it["fee"], "value").stringOrNull, token = null,
        )
        HistoryStreams.INTERNAL -> Item(
            hash = it["transaction_hash"].stringOrNull, index = long(it["index"]), block = long(it["block_number"]), time = it["timestamp"].stringOrNull,
            from = address(it["from"]), to = address(it["to"]), value = it["value"].stringOrNull,
            ok = it["success"] == JsonValue.Bool(true), fee = null, token = null,
        )
        else -> Item(
            hash = it["transaction_hash"].stringOrNull, index = long(it["log_index"]), block = long(it["block_number"]), time = it["timestamp"].stringOrNull,
            from = address(it["from"]), to = address(it["to"]), value = at(it["total"], "value").stringOrNull,
            ok = true, fee = null, token = address(at(it["token"], "address_hash")),
        )
    }

    override val headPath = "/api/v2/blocks" to mapOf("type" to "block")

    override fun head(body: JsonValue): Long? = body["items"].arr.firstOrNull()?.let { long(it["height"]) }

    override fun countersPath(account: String) = "/api/v2/addresses/$account/counters"

    override fun total(body: JsonValue): Long = listOf("transactions_count", "token_transfers_count").sumOf { long(body[it]) ?: 0 }

    private val EMPTY = Item(null, null, null, null, null, null, null, false, null, null)

    private fun at(v: JsonValue, key: String): JsonValue = if (v is JsonValue.Obj) v[key] else JsonValue.Null

    private fun address(v: JsonValue): String? = (if (v is JsonValue.Obj) v["hash"] else v).stringOrNull
}

internal fun long(v: JsonValue): Long? = when (v) {
    is JsonValue.Num -> v.raw.toLongOrNull()
    is JsonValue.Str -> v.value.toLongOrNull()
    else -> null
}

object RoutescanApi : HistoryApi {
    override val id = "routescan"
    override val pageParams = mapOf("limit" to PAGE.toString())

    private val VALUE_TYPES = setOf("CALL", "CREATE", "CREATE2", "SELFDESTRUCT")

    override fun path(stream: String, account: String): String = "/address/$account" + when (stream) {
        HistoryStreams.TXS -> "/transactions"
        HistoryStreams.INTERNAL -> "/internal-operations"
        else -> "/erc20-transfers"
    }

    override fun streamParams(stream: String, token: String?): Map<String, String> = emptyMap()

    override fun cursorParams(cursor: String): Map<String, String> = mapOf("next" to cursor)

    override fun page(stream: String, body: JsonValue): Page {
        val items = body["items"].arr.map { runCatching { item(stream, it) }.getOrDefault(EMPTY) }
        val link = body["link"]
        val token = if (link is JsonValue.Obj) link["nextToken"].stringOrNull?.takeIf { it.isNotEmpty() } else null
        return Page(items, token)
    }

    private fun item(stream: String, it: JsonValue): Item = when (stream) {
        HistoryStreams.TXS -> Item(
            hash = it["id"].stringOrNull, index = null, block = long(it["blockNumber"]), time = it["timestamp"].stringOrNull,
            from = it["from"].stringOrNull, to = it["to"].stringOrNull, value = it["value"].stringOrNull,
            ok = it["status"] == JsonValue.Bool(true), fee = fee(it), token = null,
        )
        HistoryStreams.INTERNAL -> {
            val op = long(it["opIndex"])
            Item(
                hash = it["txHash"].stringOrNull, index = op, block = long(it["blockNumber"]), time = it["timestamp"].stringOrNull,
                from = it["from"].stringOrNull, to = it["to"].stringOrNull, value = it["value"].stringOrNull,
                ok = it["status"] == JsonValue.Bool(true) && op != 0L && it["type"].stringOrNull?.uppercase() in VALUE_TYPES,
                fee = null, token = null,
            )
        }
        else -> Item(
            hash = it["txHash"].stringOrNull, index = long(it["logIndex"]), block = long(it["blockNumber"]), time = it["timestamp"].stringOrNull,
            from = it["from"].stringOrNull, to = it["to"].stringOrNull, value = it["amount"].stringOrNull,
            ok = true, fee = null, token = it["tokenAddress"].stringOrNull,
        )
    }

    private fun fee(it: JsonValue): String? {
        val used = decimal(it["gasUsed"]) ?: return null
        val price = decimal(it["gasPrice"]) ?: return null
        return used.multiply(price).toString()
    }

    private fun decimal(v: JsonValue): java.math.BigInteger? = when (v) {
        is JsonValue.Str -> v.value.toBigIntegerOrNull()
        is JsonValue.Num -> v.raw.toBigIntegerOrNull()
        else -> null
    }

    override val headPath = "/blocks" to mapOf("limit" to "1")

    override fun head(body: JsonValue): Long? = body["items"].arr.firstOrNull()?.let { long(it["number"]) }

    override fun countersPath(account: String): String? = null

    override fun total(body: JsonValue): Long? = null

    const val PAGE = 100

    private val EMPTY = Item(null, null, null, null, null, null, null, false, null, null)
}
