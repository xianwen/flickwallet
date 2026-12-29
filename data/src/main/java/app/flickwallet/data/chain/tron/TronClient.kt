package app.flickwallet.data.chain.tron

import java.math.BigInteger
import java.security.MessageDigest
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.json.jBool
import app.flickwallet.data.json.jObj
import app.flickwallet.data.json.jStr
import app.flickwallet.data.model.TronProvider
import app.flickwallet.data.net.HostCaps
import app.flickwallet.data.net.HostLimiter
import app.flickwallet.data.net.ExchangeRequest
import app.flickwallet.data.net.ProviderExchange
import app.flickwallet.sync.provider.Attempt
import app.flickwallet.sync.provider.ProviderNode
import app.flickwallet.data.net.NetFailure
import app.flickwallet.data.net.refusal
import app.flickwallet.data.net.ProviderHealth
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.rpc.sleepAware
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

import app.flickwallet.data.json.JsonShapeException
import app.flickwallet.data.send.CheckedTx
import app.flickwallet.data.sync.DispatchWindow
internal data class TronBlock(val number: Long, val id: String, val timestampMs: Long)

data class TronAccount(val activated: Boolean, val balanceSun: Long)

data class TronResources(val freeNetLimit: Long, val freeNetUsed: Long, val netLimit: Long, val netUsed: Long, val energyLimit: Long, val energyUsed: Long) {
    val freeNetLeft: Long get() = (freeNetLimit - freeNetUsed).coerceAtLeast(0)
    val netLeft: Long get() = (netLimit - netUsed).coerceAtLeast(0)
    val energyLeft: Long get() = (energyLimit - energyUsed).coerceAtLeast(0)
}

data class TronChainParams(val energyFeeSun: Long, val bandwidthFeeSun: Long, val createAccountFeeSun: Long, val newAccountFeeSun: Long)

data class TronTxInfo(val blockNumber: Long, val blockTimeMs: Long, val feeSun: Long, val ok: Boolean, val error: String?)

sealed interface TronBroadcast {
    data class Accepted(val txid: String) : TronBroadcast

    data class Refused(val code: String, val message: String) : TronBroadcast {
        val alreadyKnown: Boolean get() = code == "DUP_TRANSACTION_ERROR"

        val final: Boolean get() = code in FINAL_CODES
    }

    companion object {
        val FINAL_CODES = setOf("SIGERROR", "TOO_BIG_TRANSACTION_ERROR", "TAPOS_ERROR", "CONTRACT_VALIDATE_ERROR")
    }
}

data class TronTransfer(
    val txid: String,
    val from: String,
    val to: String,
    val amount: BigInteger,
    val timestampMs: Long,
    val blockNumber: Long?,
    val ok: Boolean,
    val feeSun: Long? = null,
)

data class TronTxCall(val owner: String, val contract: String?, val data: String?, val to: String? = null, val amount: BigInteger? = null)

data class TronPage(val items: List<TronTransfer>, val next: String?, val skipped: List<TronSkip> = emptyList())

data class TronSkip(val id: String, val index: Int)

class TronHost(
    val provider: TronProvider,
    private val clock: Clock,
    val limiter: HostLimiter = HostLimiter(provider.host, provider.caps, clock = clock.sleepAware(), elapsedHolds = true),
    val health: ProviderHealth = ProviderHealth(clock.sleepAware()),
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    val id: String get() = provider.id

    suspend fun post(attempt: Attempt<TronApi>, path: String, body: JsonValue, foreground: Boolean, maxBytes: Long = MAX_BYTES): JsonValue = post(attempt, path, body, { foreground }, maxBytes)

    suspend fun post(attempt: Attempt<TronApi>, path: String, body: JsonValue, foreground: () -> Boolean, maxBytes: Long = MAX_BYTES): JsonValue {
        val request = Request.Builder().url(provider.url + path).post(JsonValue.toJson(body).toRequestBody(JSON)).build()
        return call(attempt, request, foreground, maxBytes, path)
    }

    suspend fun get(attempt: Attempt<TronApi>, path: String, query: Map<String, String>, foreground: Boolean, maxBytes: Long = MAX_BYTES): JsonValue {
        val base = provider.historyUrl ?: throw NetFailure.Refused(404, "no history API at ${provider.host}")
        val url = (base + path).toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        return call(attempt, Request.Builder().url(url).get().build(), { foreground }, maxBytes, path, history = true)
    }

    private suspend fun call(attempt: Attempt<TronApi>, request: Request, foreground: () -> Boolean, maxBytes: Long, what: String, history: Boolean = false): JsonValue {
        check(attempt.peer.host === this)
        if (health.breakerOpen && !health.probeDue()) throw NetFailure.Unreachable(java.io.IOException("breaker open"))
        DispatchWindow.check()
        return limiter.pass(foreground, if (history) HISTORY else null) {
            DispatchWindow.check()
            val exchange = ProviderExchange.start(attempt.dispatch(attempt.peer, ExchangeRequest(request, timeoutMs, maxBytes, clock::nowMs)))
            health.attempt {
                try {
                    val start = clock.monoMs()
                    val v = parse(exchange.text(), what)
                    health.onSuccess((clock.monoMs() - start).coerceAtLeast(0), slowSample = request.method != "GET")
                    limiter.answered()
                    v
                } catch (e: NetFailure) {
                    noteFailure(e)
                    throw e
                }
            }
        }
    }

    private fun noteFailure(e: NetFailure) {
        when (e) {
            is NetFailure.RateLimited -> {
                limiter.holdFor(e.retryAfterMs ?: DEFAULT_429_MS)
                health.onFailure(e, breaker = false)
            }
            is NetFailure.Refused -> {
                if (refusal(e.status)) limiter.refused()
                health.onFailure(e)
            }
            else -> health.onFailure(e)
        }
    }

    companion object {
        const val HISTORY = "history"

        const val TIMEOUT_MS = 10_000L

        const val MAX_BYTES = 1L * 1024 * 1024

        const val DEFAULT_429_MS = 6_000L

        private val JSON = "application/json".toMediaType()

        internal fun parse(text: String, what: String): JsonValue {
            if (text.isBlank()) throw NetFailure.Malformed("empty answer from $what")
            val v = try {
                JsonValue.parse(text)
            } catch (e: Exception) {
                throw NetFailure.Malformed("bad JSON from $what", e)
            }
            if (v !is JsonValue.Obj) throw NetFailure.Malformed("not an object from $what")
            v.fields["Error"]?.let { throw NetFailure.Malformed("$what: ${it.stringOrNull?.take(120) ?: "error"}") }
            return v
        }
    }
}

internal object TronJson {
    fun long(v: JsonValue, what: String): Long = (v as? JsonValue.Num)?.raw?.toLongOrNull() ?: throw NetFailure.Malformed("bad $what")

    fun longOr0(v: JsonValue, what: String): Long = if (v.isNull) 0 else long(v, what)

    fun hex64(v: JsonValue, what: String): String = v.stringOrNull?.lowercase()?.takeIf { HEX64.matches(it) } ?: throw NetFailure.Malformed("bad $what")

    private val HEX64 = Regex("^[0-9a-f]{64}$")
    val TXID = HEX64
}

class TronApi(val host: TronHost) {
    internal val control: ProviderNode = object : ProviderNode {
        override val isolated get() = host.health.breakerOpen
        override val probeDue get() = host.health.probeDue()
        override val cost get() = host.health.score()
        override val pages get() = host.provider.historyUrl != null
        override val origin get() = host.provider.host
        override fun claimProbe() = host.health.takeProbe()
    }

    private inline fun <T> shape(block: () -> T): T = try {
        block()
    } catch (e: JsonShapeException) {
        throw NetFailure.Malformed(e.message ?: "bad answer", e)
    }

    internal suspend fun head(attempt: Attempt<TronApi>, solid: Boolean, foreground: Boolean = false): TronBlock {
        return shape {
            header(host.post(attempt, if (solid) "/walletsolidity/getblock" else "/wallet/getblock", jObj("detail" to jBool(false)), foreground))
        }
    }

    internal suspend fun headerAt(attempt: Attempt<TronApi>, height: Long): TronBlock = shape {
        val request = jObj("id_or_num" to jStr(height.toString()), "detail" to jBool(false))
        header(host.post(attempt, "/wallet/getblock", request, foreground = false))
    }

    private fun header(v: JsonValue): TronBlock {
        val raw = v["block_header"]["raw_data"]
        return TronBlock(
            TronJson.long(raw["number"], "block number"),
            TronJson.hex64(v["blockID"], "block id"),
            TronJson.long(raw["timestamp"], "block time"),
        )
    }

    suspend fun account(attempt: Attempt<TronApi>, address: String, foreground: Boolean = false): TronAccount {
        return shape {
            val v = host.post(attempt, "/wallet/getaccount", jObj("address" to jStr(address), "visible" to jBool(true)), foreground)
            if (v.obj.isEmpty()) return TronAccount(false, 0)
            val echoed = v["address"].stringOrNull
            if (echoed != null && echoed != address) throw NetFailure.Malformed("account answer for another address")
            return TronAccount(true, TronJson.longOr0(v["balance"], "balance"))
        }
    }

    suspend fun resources(attempt: Attempt<TronApi>, address: String, foreground: Boolean = false): TronResources {
        return shape {
            val v = host.post(attempt, "/wallet/getaccountresource", jObj("address" to jStr(address), "visible" to jBool(true)), foreground)
            fun f(k: String) = TronJson.longOr0(v[k], k)
            return TronResources(f("freeNetLimit"), f("freeNetUsed"), f("NetLimit"), f("NetUsed"), f("EnergyLimit"), f("EnergyUsed"))
        }
    }

    suspend fun trc20Balance(attempt: Attempt<TronApi>, owner: String, contract: String, foreground: Boolean = false): BigInteger {
        return shape {
            val v = host.post(attempt,
                "/wallet/triggerconstantcontract",
                jObj(
                    "owner_address" to jStr(owner),
                    "contract_address" to jStr(contract),
                    "function_selector" to jStr("balanceOf(address)"),
                    "parameter" to jStr(TronAddress.abiWord(owner)),
                    "visible" to jBool(true),
                ),
                foreground,
            )
            val r = v["result"]
            if (r["result"] != JsonValue.Bool(true)) throw NetFailure.Malformed("balanceOf: ${r["code"].stringOrNull ?: "no result"}")
            val ret = v["transaction"]["ret"].let { if (it is JsonValue.Arr) it.items.firstOrNull() else null }
            val contractRet = ret?.get("contractRet")?.stringOrNull
            if (contractRet != null && contractRet != "SUCCESS") throw NetFailure.Malformed("balanceOf: $contractRet")
            val word = (v["constant_result"] as? JsonValue.Arr)?.items?.singleOrNull()?.stringOrNull
            if (word == null || !HEX_WORD.matches(word)) throw NetFailure.Malformed("balanceOf: bad result")
            return BigInteger(word, 16)
        }
    }

    suspend fun estimateEnergy(attempt: Attempt<TronApi>, owner: String, contract: String, to: String, units: BigInteger, foreground: Boolean = true): Long {
        return shape {
            require(units.signum() > 0 && units.bitLength() <= 255) { "bad units" }
            val v = host.post(attempt,
                "/wallet/triggerconstantcontract",
                jObj(
                    "owner_address" to jStr(owner),
                    "contract_address" to jStr(contract),
                    "function_selector" to jStr("transfer(address,uint256)"),
                    "parameter" to jStr(TronAddress.abiWord(to) + "%064x".format(units)),
                    "visible" to jBool(true),
                ),
                foreground,
            )
            if (v["result"]["result"] != JsonValue.Bool(true)) throw NetFailure.Malformed("estimate: ${v["result"]["code"].stringOrNull ?: "no result"}")
            val ret = v["transaction"]["ret"].let { if (it is JsonValue.Arr) it.items.firstOrNull() else null }
            val contractRet = ret?.get("contractRet")?.stringOrNull
            if (contractRet != null && contractRet != "SUCCESS") throw NetFailure.Malformed("estimate: $contractRet")
            val energy = TronJson.longOr0(v["energy_used"], "energy_used")
            if (energy <= 0) throw NetFailure.Malformed("estimate: no energy_used")
            return energy
        }
    }

    suspend fun chainParams(attempt: Attempt<TronApi>, foreground: Boolean = true): TronChainParams {
        return shape {
            val v = host.post(attempt, "/wallet/getchainparameters", jObj(), foreground)
            val list = (v["chainParameter"] as? JsonValue.Arr)?.items ?: throw NetFailure.Malformed("no chainParameter")
            val m = HashMap<String, Long>()
            for (p in list) {
                val k = p["key"].stringOrNull ?: continue
                m[k] = TronJson.longOr0(p["value"], k)
            }
            val params = TronChainParams(
                m["getEnergyFee"] ?: 0, m["getTransactionFee"] ?: 0,
                m["getCreateAccountFee"] ?: 0, m["getCreateNewAccountFeeInSystemContract"] ?: 0,
            )
            if (params.energyFeeSun <= 0 || params.bandwidthFeeSun <= 0) throw NetFailure.Malformed("chain parameters without fees")
            val all = listOf(params.energyFeeSun, params.bandwidthFeeSun, params.createAccountFeeSun, params.newAccountFeeSun)
            if (all.any { it < 0 || it > MAX_PARAM_SUN }) throw NetFailure.Malformed("chain parameters out of range")
            return params
        }
    }

    suspend fun txInfo(attempt: Attempt<TronApi>, txid: String, solid: Boolean, foreground: Boolean = false): TronTxInfo? {
        return shape {
            require(TronJson.TXID.matches(txid)) { "not a txid" }
            val v = host.post(attempt, if (solid) "/walletsolidity/gettransactioninfobyid" else "/wallet/gettransactioninfobyid", jObj("value" to jStr(txid), "visible" to jBool(true)), foreground)
            if (v.obj.isEmpty()) return null
            if (v["id"].stringOrNull?.lowercase() != txid) throw NetFailure.Malformed("transaction info for another txid")
            val failed = v["result"].stringOrNull == "FAILED"
            val receipt = v["receipt"]["result"].stringOrNull
            val ok = !failed && (receipt == null || receipt == "SUCCESS")
            return TronTxInfo(
                TronJson.long(v["blockNumber"], "block number"),
                TronJson.long(v["blockTimeStamp"], "block time"),
                TronJson.longOr0(v["fee"], "fee"),
                ok,
                if (ok) null else (v["resMessage"].stringOrNull ?: receipt ?: "failed").take(200),
            )
        }
    }

    suspend fun txOwner(attempt: Attempt<TronApi>, txid: String, foreground: Boolean = false): String? = txCall(attempt, txid, foreground)?.owner

    suspend fun txCall(attempt: Attempt<TronApi>, txid: String, foreground: Boolean = false): TronTxCall? = txCall(attempt, txid) { foreground }

    suspend fun txCall(attempt: Attempt<TronApi>, txid: String, foreground: () -> Boolean): TronTxCall? {
        return shape {
            require(TronJson.TXID.matches(txid)) { "not a txid" }
            val v = host.post(attempt, "/wallet/gettransactionbyid", jObj("value" to jStr(txid), "visible" to jBool(true)), foreground)
            if (v.obj.isEmpty()) return null
            if (v["txID"].stringOrNull?.lowercase() != txid) throw NetFailure.Malformed("transaction for another txid")
            val c = (v["raw_data"]["contract"] as? JsonValue.Arr)?.items?.singleOrNull() ?: throw NetFailure.Malformed("bad contract")
            val p = c["parameter"]["value"]
            val owner = p["owner_address"].stringOrNull?.let(TronAddress::normalize) ?: throw NetFailure.Malformed("bad owner_address")
            return when (c["type"].stringOrNull) {
                "TriggerSmartContract" -> TronTxCall(owner, p["contract_address"].stringOrNull?.let(TronAddress::normalize), p["data"].stringOrNull?.lowercase())
                "TransferContract" -> TronTxCall(
                    owner, null, null,
                    to = p["to_address"].stringOrNull?.let(TronAddress::normalize) ?: throw NetFailure.Malformed("bad to_address"),
                    amount = BigInteger.valueOf(TronJson.long(p["amount"], "amount")),
                )
                else -> TronTxCall(owner, null, null)
            }
        }
    }

    suspend fun broadcast(attempt: Attempt<TronApi>, tx: CheckedTx): TronBroadcast {
        val txid = tx.hash
        val rawHex = tx.rawHex
        return shape {
            val v = host.post(attempt, "/wallet/broadcasthex", jObj("transaction" to jStr(rawHex)), foreground = true)
            val named = v["txid"].stringOrNull?.lowercase()
            if (v["result"] == JsonValue.Bool(true)) {
                if (named != null && named != txid) throw NetFailure.Malformed("broadcast answered another txid")
                return TronBroadcast.Accepted(txid)
            }
            val code = v["code"].stringOrNull ?: throw NetFailure.Malformed("broadcast: no result")
            return TronBroadcast.Refused(code, v["message"].stringOrNull?.take(200) ?: "")
        }
    }

    suspend fun trxTransfers(attempt: Attempt<TronApi>, address: String, fingerprint: String?, limit: Int = PAGE, foreground: Boolean = false, unsolidified: Boolean = false): TronPage {
        return shape {
            val q = solidity(unsolidified).apply { put("limit", limit.toString()); put("search_internal", "false") }
            fingerprint?.let { q["fingerprint"] = it }
            val v = host.get(attempt, "/v1/accounts/$address/transactions", q, foreground)
            return decodePage(v, { skipId(it, "txID", event = false) }) { t ->
                val c = (t["raw_data"]["contract"] as? JsonValue.Arr)?.items?.singleOrNull() ?: return@decodePage null
                if (c["type"].stringOrNull != "TransferContract") return@decodePage null
                val p = c["parameter"]["value"]
                val from = p["owner_address"].stringOrNull?.let(TronAddress::normalize) ?: throw NetFailure.Malformed("bad owner_address")
                val to = p["to_address"].stringOrNull?.let(TronAddress::normalize) ?: throw NetFailure.Malformed("bad to_address")
                val r0 = (t["ret"] as? JsonValue.Arr)?.items?.firstOrNull()
                val ret = r0?.get("contractRet")?.stringOrNull
                val fee = r0?.get("fee")?.takeIf { !it.isNull }?.let { TronJson.long(it, "fee") }
                if (fee != null && fee < 0) throw NetFailure.Malformed("bad fee")
                if (TronJson.long(p["amount"], "amount") == 0L) return@decodePage null
                TronTransfer(
                    TronJson.hex64(t["txID"], "txID"), from, to,
                    BigInteger.valueOf(TronJson.long(p["amount"], "amount")),
                    TronJson.long(t["block_timestamp"], "block_timestamp"),
                    TronJson.long(t["blockNumber"], "blockNumber"),
                    ret == null || ret == "SUCCESS",
                    fee,
                )
            }
        }
    }

    suspend fun trc20Transfers(attempt: Attempt<TronApi>, address: String, contract: String, fingerprint: String?, limit: Int = PAGE, foreground: Boolean = false, unsolidified: Boolean = false): TronPage {
        return shape {
            val q = solidity(unsolidified).apply { put("limit", limit.toString()); put("contract_address", contract) }
            fingerprint?.let { q["fingerprint"] = it }
            val v = host.get(attempt, "/v1/accounts/$address/transactions/trc20", q, foreground)
            return decodePage(v, { skipId(it, "transaction_id", event = true) }) { t ->
                if (t["token_info"]["address"].stringOrNull != contract || t["type"].stringOrNull != "Transfer") return@decodePage null
                val value = t["value"].stringOrNull?.toBigIntegerOrNull()?.takeIf { it.signum() >= 0 } ?: throw NetFailure.Malformed("bad value")
                if (value.signum() == 0) return@decodePage null
                TronTransfer(
                    TronJson.hex64(t["transaction_id"], "transaction_id"),
                    t["from"].stringOrNull?.let(TronAddress::normalize) ?: throw NetFailure.Malformed("bad from"),
                    t["to"].stringOrNull?.let(TronAddress::normalize) ?: throw NetFailure.Malformed("bad to"),
                    value, TronJson.long(t["block_timestamp"], "block_timestamp"), null, true,
                )
            }
        }
    }

    private fun solidity(unsolidified: Boolean): LinkedHashMap<String, String> =
        if (unsolidified) linkedMapOf() else linkedMapOf("only_confirmed" to "true")

    private inline fun decodePage(v: JsonValue, idOf: (JsonValue) -> String, decode: (JsonValue) -> TronTransfer?): TronPage {
        val items = ArrayList<TronTransfer>()
        val skipped = ArrayList<TronSkip>()
        for ((i, t) in page(v).withIndex()) {
            try {
                decode(t)?.let { items += it }
            } catch (_: NetFailure.Malformed) {
                skipped += TronSkip(idOf(t), i)
            } catch (_: JsonShapeException) {
                skipped += TronSkip(idOf(t), i)
            }
        }
        return TronPage(items, next(v), skipped)
    }

    private fun page(v: JsonValue): List<JsonValue> {
        if (v["success"] != JsonValue.Bool(true)) throw NetFailure.Malformed("history: no success")
        return (v["data"] as? JsonValue.Arr)?.items ?: throw NetFailure.Malformed("history: no data")
    }

    private fun next(v: JsonValue): String? = v["meta"]["fingerprint"].stringOrNull?.takeIf { it.isNotEmpty() }

    companion object {
        const val PAGE = 50

        const val MAX_PARAM_SUN = 100_000_000L
        private val HEX_WORD = Regex("^[0-9a-fA-F]{64}$")

        internal fun skipId(t: JsonValue, txid: String, event: Boolean): String {
            val text = runCatching { JsonValue.toJson(t) }.getOrElse { t.toString() }
            val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
            val id = (t as? JsonValue.Obj)?.fields?.get(txid)?.stringOrNull?.lowercase()?.takeIf { TronJson.TXID.matches(it) }
            return when {
                id == null -> "x" + hash.take(16)
                event -> id + "-" + hash.take(8)
                else -> id
            }
        }
    }
}
