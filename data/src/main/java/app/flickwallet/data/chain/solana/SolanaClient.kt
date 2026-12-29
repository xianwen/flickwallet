package app.flickwallet.data.chain.solana

import java.math.BigInteger
import java.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import app.flickwallet.core.*
import app.flickwallet.data.json.*
import app.flickwallet.data.model.*
import app.flickwallet.data.rpc.*
import app.flickwallet.data.send.CheckedTx

internal const val TOKEN = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA"
internal const val SYSTEM = "11111111111111111111111111111111"
internal const val UNSUPPORTED_VERSION = -32015L
internal val confirmed = jObj("commitment" to jStr("confirmed"))
internal val finalized = jObj("commitment" to jStr("finalized"))
internal fun JsonValue.number() = (this as JsonValue.Num).raw.toLong().also { require(it >= 0) }
internal fun ByteArray.base64() = jStr(Base64.getEncoder().encodeToString(this))

internal object SolanaRpcRules : JsonRpcRules {
    override val chain = ChainKind.SOLANA
    override val requireIdentityForReads = true
    override val minimumRefusals = 2
    override val blockMs = 400L
    override val maxAheadBlocks = 9_000L
    override fun isRateLimit(e: RpcResult.Err) = e.code == 429L || e.code == -32005L
    override fun failsOver(e: RpcResult.Err) = e.code != UNSUPPORTED_VERSION &&
        (e.code in -32016L..-32001L || e.code == -32601L || e.code == -32020L)
    override fun refusesQuery(e: RpcResult.Err) = e.code == -32602L || e.code == UNSUPPORTED_VERSION
    override fun broadcastCall(tx: CheckedTx) = RpcCall("sendTransaction", listOf(tx.raw.base64(),
        jObj("encoding" to jStr("base64"), "preflightCommitment" to jStr("confirmed"), "skipPreflight" to jBool(false))))
    override fun txId(tx: CheckedTx) = FlickCore.solanaId(tx.raw)
    override fun accepts(result: JsonValue, txId: String) = result.stringOrNull == txId
    override fun provesNothing(e: RpcResult.Err) = e.code != -32003L && e.code != -32602L
}

data class SolanaAccounts(
    val slot: Long,
    val balances: Map<AssetId, BigInteger>,
    val missing: Set<AssetId>,
    val frozen: Set<AssetId>,
    val system: Boolean = true,
)

internal class NotSystemWallet : IllegalArgumentException()

class SolanaClient(val net: SolanaNetwork, transport: HttpTransport = OkHttpTransport()) {
    internal val owners = TokenOwners()
    val pool = JsonRpcPool(SolanaRpcRules, net.endpoints, transport)
    private val identity = RpcIdentity(RpcCall("getGenesisHash")) { it.stringOrNull?.let { hash -> hash == net.genesis } }
    private val lock = Mutex()
    private val observedHeight = java.util.concurrent.atomic.AtomicLong()
    internal val knownHeight get() = observedHeight.get()
    internal fun noteHeight(height: Long) { observedHeight.updateAndGet { maxOf(it, height) } }
    private var retryAt = 0L

    suspend fun ready() = lock.withLock {
        val now = System.nanoTime() / 1_000_000
        if (now >= retryAt || pool.ranked().isEmpty()) {
            pool.checkIdentity(identity)
            retryAt = now + 60_000
        }
        check(pool.ranked().isNotEmpty()) { "Solana unavailable" }
    }

    suspend fun probeEndpoints() {
        ready()
        pool.probeEach(listOf(RpcCall("getSlot")))
    }

    internal suspend fun call(method: String, vararg params: JsonValue): JsonValue {
        ready()
        return pool.call(RpcCall(method, params.toList()))
    }

    internal suspend fun fromAny(call: RpcCall): JsonValue? {
        ready()
        return pool.batchEach(listOf(call)).firstNotNullOfOrNull { (it?.singleOrNull() as? RpcResult.Ok)?.value?.takeUnless { v -> v.isNull } }
    }

    fun addresses(owner: String) = mapOf(AssetId.SOL to owner) + net.mints.mapValues { FlickCore.solanaAta(owner, it.value) }

    suspend fun accounts(owner: String, own: Boolean = false): SolanaAccounts {
        val keys = addresses(owner)
        val result = call("getMultipleAccounts", JsonValue.Arr(keys.values.map(::jStr)),
            jObj("commitment" to jStr("confirmed"), "encoding" to jStr("jsonParsed")))
        val values = result["value"].arr
        require(values.size == keys.size)
        val missing = mutableSetOf<AssetId>()
        val frozen = mutableSetOf<AssetId>()
        var system = true
        val amounts = mutableMapOf<AssetId, BigInteger>()
        for ((asset, account) in keys.keys.zip(values)) {
            when {
                account.isNull -> {
                    missing += asset
                    amounts[asset] = BigInteger.ZERO
                }
                asset == AssetId.SOL -> {
                    if (account["owner"].string != SYSTEM || account["executable"] != jBool(false) ||
                        account["space"].number() != 0L) { if (own) system = false else throw NotSystemWallet() }
                    amounts[asset] = account["lamports"].number().toBigInteger()
                }
                else -> {
                    val token = runCatching { tokenAmount(account, owner, asset) }.getOrNull() ?: continue
                    owners.remember(net.mints.getValue(asset), keys.getValue(asset), owner)
                    amounts[asset] = token.first
                    if (token.second) frozen += asset
                }
            }
        }
        return SolanaAccounts(result["context"]["slot"].number(), amounts, missing, frozen, system)
    }

    private fun tokenAmount(a: JsonValue, owner: String, asset: AssetId): Pair<BigInteger, Boolean> {
        require(a["owner"].string == TOKEN && a["executable"] == jBool(false) && a["space"].number() == 165L)
        val parsed = a["data"]["parsed"]
        val info = parsed["info"]
        val state = info["state"].string
        require(parsed["type"].string == "account" && state in setOf("initialized", "frozen"))
        require(info["owner"].string == owner && info["mint"].string == net.mints.getValue(asset))
        val token = info["tokenAmount"]
        require(token["decimals"].number() == asset.decimals.toLong())
        return token["amount"].string.toULong().toString().toBigInteger() to (state == "frozen")
    }
}
