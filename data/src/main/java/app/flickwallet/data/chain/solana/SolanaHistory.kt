package app.flickwallet.data.chain.solana

import kotlinx.coroutines.CancellationException
import app.flickwallet.core.FlickCore
import app.flickwallet.data.history.*
import app.flickwallet.data.json.*
import app.flickwallet.data.model.*
import app.flickwallet.data.store.*

private fun JsonValue.list() = if (isNull) emptyList() else arr
private data class TokenAccount(val owner: String?, val mint: String)

internal class TokenOwners {
    private val owners = object : LinkedHashMap<Pair<String, String>, String>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, String>) = size > 512
    }

    @Synchronized fun remember(mint: String, account: String, owner: String) { owners[mint to account] = owner }
    @Synchronized fun lookup(mint: String, account: String) = owners[mint to account]
}

internal fun transfers(net: SolanaNetwork, owner: String, id: String, tx: JsonValue, final: Boolean, now: Long,
    owners: TokenOwners = TokenOwners(),
): List<TxRow> {
    val meta = tx["meta"]
    if (meta.obj["err"] != JsonValue.Null) return emptyList()
    val transaction = tx["transaction"]
    require(transaction["signatures"].arr.first().string == id)
    val message = transaction["message"]
    val keys = message["accountKeys"].arr.map { it["pubkey"].string }
    val payer = keys.first()
    val accounts = (meta["preTokenBalances"].list() + meta["postTokenBalances"].list()).mapNotNull { balance ->
        val mint = balance["mint"].string
        if (mint !in net.mints.values || balance["uiTokenAmount"]["decimals"].number() != net.mints.entries.first { it.value == mint }.key.decimals.toLong()) return@mapNotNull null
        val account = keys[balance["accountIndex"].number().toInt()]
        val who = balance["owner"].stringOrNull?.takeIf { it.isNotBlank() }
        if (who != null) owners.remember(mint, account, who)
        account to TokenAccount(who, mint)
    }.toMap()
    val inner = meta["innerInstructions"].list().associate { it["index"].number().toInt() to it["instructions"].arr }
    val instructions = message["instructions"].arr.flatMapIndexed { index, ix -> listOf(ix) + inner[index].orEmpty() }
    val time = tx["blockTime"].takeUnless { it.isNull }?.number()?.let { Math.multiplyExact(it, 1000L) }
    var feeAvailable = payer == owner
    return instructions.mapIndexedNotNull { index, ix ->
        val parsed = ix["parsed"] as? JsonValue.Obj ?: return@mapIndexedNotNull null
        val type = parsed["type"].stringOrNull
        if (type != "transfer" && type != "transferChecked") return@mapIndexedNotNull null
        val info = parsed["info"]
        val source = info["source"].stringOrNull ?: return@mapIndexedNotNull null
        val dest = info["destination"].stringOrNull ?: return@mapIndexedNotNull null
        if (source !in keys || dest !in keys) return@mapIndexedNotNull null
        val (asset, from, to) = when (ix["programId"].string) {
            SYSTEM -> Triple(AssetId.SOL, source, dest)
            TOKEN -> {
                val dst = accounts[dest] ?: return@mapIndexedNotNull null
                val src = accounts[source]
                if (src != null && src.mint != dst.mint) return@mapIndexedNotNull null
                if (type == "transferChecked" && info["mint"].string != dst.mint) return@mapIndexedNotNull null
                val ata = FlickCore.solanaAta(owner, dst.mint)
                val token = net.mints.entries.first { it.value == dst.mint }.key
                when {
                    dest == ata && (dst.owner == null || dst.owner == owner) && source != dest ->
                        Triple(token, src?.owner ?: owners.lookup(dst.mint, source) ?: source, owner)
                    source == ata && src?.owner == owner && dst.owner != null ->
                        Triple(token, owner, dst.owner)
                    else -> return@mapIndexedNotNull null
                }
            }
            else -> return@mapIndexedNotNull null
        }
        if (from == to || (from != owner && to != owner)) return@mapIndexedNotNull null
        val amount = if (asset == AssetId.SOL) info["lamports"].number().toBigInteger()
            else (if (type == "transfer") info else info["tokenAmount"])["amount"].string.toULong().toString().toBigInteger()
        if (amount.signum() == 0) return@mapIndexedNotNull null
        TxRow(hash = id, logIndex = index.toLong(), direction = if (from == owner) Direction.OUT else Direction.IN,
            asset = asset, counterparty = if (from == owner) to else from, amount = amount,
            status = if (final) TxStatus.FINAL else TxStatus.CONFIRMED, block = tx["slot"].number(), blockTime = time,
            fee = if (feeAvailable && from == owner) meta["fee"].number().toBigInteger().also { feeAvailable = false } else null,
            txSender = payer, createdAt = time ?: now, updatedAt = now)
    }
}

internal suspend fun SolanaClient.transaction(id: String, final: Boolean) = call("getTransaction", jStr(id),
    jObj("encoding" to jStr("jsonParsed"), "maxSupportedTransactionVersion" to JsonValue.Num("0"),
        "commitment" to jStr(if (final) "finalized" else "confirmed")))

class SolanaHistory(private val sync: SolanaSync) : PagedHistory {
    override val pauseMs = 300L
    override val recheckAfterMs = 15 * 60_000L
    override suspend fun streams(walletId: Long) = sync.repository(walletId)?.let { sync.client.addresses(it.address).values.toList() }.orEmpty()

    override suspend fun next(walletId: Long, stream: String, pace: suspend () -> Unit): FirstResult {
        val repo = sync.repository(walletId) ?: return FirstResult.Done
        val key = "hist_sol_$stream"
        val cursor = repo.meta(key)?.takeUnless { it == "done" }
        return try {
            pace()
            val next = page(repo, stream, cursor, mutableSetOf(), true)
            if (next != null) repo.putMeta(key, next)
            if (next == null) FirstResult.Done else FirstResult.More
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { FirstResult.Failed(null) }
    }

    internal suspend fun page(repo: WalletRepository, stream: String, before: String?, seen: MutableSet<String>, older: Boolean): String? {
        val options = mutableMapOf<String, JsonValue>("limit" to JsonValue.Num("5"),
            "commitment" to jStr(if (older) "finalized" else "confirmed"))
        val key = "hist_sol_live_$stream"
        val previous = if (older) null else repo.meta(key)
        val interval = previous?.split('|').orEmpty()
        val until = interval.firstOrNull().orEmpty()
        if (until.isNotEmpty()) options["until"] = jStr(until)
        (before ?: interval.getOrNull(2))?.let { options["before"] = jStr(it) }
        val page = sync.client.call("getSignaturesForAddress", jStr(stream), JsonValue.Obj(options)).arr
        for (item in page) {
            val id = item["signature"].string
            require(id.isNotBlank() && '|' !in id && "err" in item.obj)
            if (id in seen || item["err"] != JsonValue.Null) continue
            val final = older || item["confirmationStatus"].stringOrNull == "finalized"
            val tx = sync.client.transaction(id, final)
            check(!tx.isNull && tx["slot"].number() == item["slot"].number())
            require(tx["meta"].obj["err"] == JsonValue.Null)
            transfers(sync.client.net, repo.address, id, tx, final, sync.clock.nowMs(), sync.client.owners).forEach { repo.upsertTransfer(it) }
            seen.add(id)
        }
        val next = page.lastOrNull()?.takeIf { page.size == 5 }?.get("signature")?.string
        if (!older) {
            val newest = interval.getOrNull(1)?.takeIf { it.isNotEmpty() }
                ?: page.firstOrNull { it["confirmationStatus"].stringOrNull == "finalized" }?.get("signature")?.string
            val checkpoint = if (next != null && previous != null) "$until|${newest.orEmpty()}|$next"
                else newest ?: until
            if (checkpoint != previous) repo.putMeta(key, checkpoint)
        }
        return next
    }
}
