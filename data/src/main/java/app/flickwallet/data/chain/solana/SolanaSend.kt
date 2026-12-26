package app.flickwallet.data.chain.solana

import java.math.BigInteger
import app.flickwallet.data.format.Money
import kotlinx.coroutines.*
import app.flickwallet.core.*
import app.flickwallet.data.json.*
import app.flickwallet.data.model.*
import app.flickwallet.data.rpc.*
import app.flickwallet.data.send.*
import app.flickwallet.data.store.*

internal fun priority(samples: List<Long>) = samples.sorted().getOrNull(samples.size / 2)?.coerceIn(0, 1_000_000) ?: 0L

data class SolanaSendPlan(
    override val walletId: Long, override val accountIndex: Int, override val network: Network,
    override val asset: AssetId, val instruction: CorePlan.Solana, override val fee: BigInteger,
    val rent: BigInteger, val lastHeight: Long, val quotedAt: Long,
) : SendPlan {
    override val chain get() = ChainKind.SOLANA
    override val from get() = instruction.from
    override val to get() = instruction.to
    override val amount get() = instruction.amount.toBigInteger()
    override val validity get() = Validity.UntilHeight(lastHeight)
    override val replaces: String? get() = null
    override fun core() = instruction
    val cost get() = fee + rent
    internal fun encode() = with(instruction) {
        listOf(network.name, lastHeight, from, to, amount, mint.orEmpty(), create, blockhash, units, price, rent).joinToString("|")
    }
}

internal data class StoredSolana(val network: Network, val lastHeight: Long, val core: CorePlan.Solana, val rent: BigInteger) {
    companion object {
        fun decode(text: String): StoredSolana {
            val f = text.split('|')
            require(f.size == 11)
            return StoredSolana(Network.valueOf(f[0]), f[1].toLong(), CorePlan.Solana(f[2], f[3], f[4].toLong(),
                f[5].ifEmpty { null }, f[6].toBooleanStrict(), f[7], f[8].toInt(), f[9].toLong()), f[10].toBigInteger())
        }
    }
}

suspend fun SolanaClient.quote(
    id: Long, index: Int, from: String, to: String, asset: AssetId, requested: BigInteger?, sourceAccounts: SolanaAccounts? = null,
): PlanResult<SolanaSendPlan> = coroutineScope {
    require(asset.chain == ChainKind.SOLANA && from != to)
    val start = Clock.System.monoMs()
    val source = async { sourceAccounts ?: accounts(from, own = true) }
    val target = async { try { accounts(to) } catch (_: NotSystemWallet) { null } }
    val latest = async { call("getLatestBlockhash", confirmed)["value"] }
    val samples = async {
        try { priority(call("getRecentPrioritizationFees").arr.map { it["prioritizationFee"].number() }) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { 0L }
    }
    val sender = source.await()
    if (!sender.system) {
        target.cancel(); latest.cancel(); samples.cancel()
        return@coroutineScope PlanResult.Refused("This account cannot send on Solana.")
    }
    val recipient = target.await() ?: return@coroutineScope PlanResult.Refused("This is not a Solana address.")
    val b = sender.balances
    if (asset in sender.frozen) return@coroutineScope PlanResult.Refused("Your ${asset.symbol} account is frozen.")
    if (asset in recipient.frozen) return@coroutineScope PlanResult.Refused("Recipient’s ${asset.symbol} account is frozen.")
    if (asset !in b || asset !in recipient.balances) return@coroutineScope PlanResult.Refused("Invalid ${asset.symbol} account.")
    val token = net.mints[asset]
    val create = token != null && asset in recipient.missing
    val rent = if (create) call("getMinimumBalanceForRentExemption", JsonValue.Num("165"), confirmed).number().toBigInteger() else BigInteger.ZERO
    val amount = requested ?: b.getValue(asset)
    if (amount.signum() <= 0 || (token != null && amount > b.getValue(asset))) return@coroutineScope PlanResult.Refused("Not enough ${asset.symbol}.")
    val block = latest.await()
    val instruction = CorePlan.Solana(from, to, amount.longValueExact(), token, create, block["blockhash"].string,
        if (create) 100_000 else if (token != null) 35_000 else 5_000, samples.await())
    fun message(p: CorePlan.Solana) = FlickCore.solanaMessage(net.network, p)
    suspend fun fee(p: CorePlan.Solana) = call("getFeeForMessage", message(p).base64(), confirmed)["value"].number().also {
        require(it in 1..1_000_000 && it >= 5_000 + (p.price * p.units + 999_999) / 1_000_000)
    }.toBigInteger()
    val networkFee = fee(instruction)
    val sol = b.getValue(AssetId.SOL)
    val spendable = sol - networkFee - rent
    val send = if (requested == null && token == null) spendable else amount
    if (token == null && (send.signum() <= 0 || send > spendable))
        return@coroutineScope PlanResult.Refused("Not enough SOL for this amount and the fee.")
    if (sol < networkFee) return@coroutineScope PlanResult.Refused("Not enough SOL for the fee.")
    if (spendable.signum() < 0)
        return@coroutineScope PlanResult.Refused("Not enough SOL for account setup.", setupCost = rent)
    val left = if (token == null) spendable - send else spendable
    val newWallet = token == null && recipient.balances.getValue(AssetId.SOL).signum() == 0
    if (newWallet || left.signum() > 0) {
        val minimum = call("getMinimumBalanceForRentExemption", JsonValue.Num("0"), confirmed).number().toBigInteger()
        require(minimum.signum() > 0)
        val cost = Money.solCost(minimum).replace(" ", Money.NBSP)
        if (newWallet && send < minimum) return@coroutineScope PlanResult.Refused("A new address needs at least $cost.")
        if (left.signum() > 0 && left < minimum) {
            return@coroutineScope PlanResult.Refused(if (token == null) "Leave $cost or use Max." else "Not enough SOL. $cost must stay.")
        }
    }
    val final = instruction.copy(amount = send.longValueExact())
    if (final != instruction) check(fee(final) == networkFee)
    val raw = byteArrayOf(1) + ByteArray(64) + message(final)
    val simulation = call("simulateTransaction", raw.base64(), jObj("encoding" to jStr("base64"),
        "commitment" to jStr("confirmed"), "sigVerify" to jBool(false)))["value"]
    if (simulation.obj["err"] != JsonValue.Null) return@coroutineScope PlanResult.Refused("Transfer unavailable.", retryable = true)
    val height = block["lastValidBlockHeight"].number()
    noteHeight(call("getBlockHeight", confirmed).number())
    if (height - knownHeight < 100) return@coroutineScope PlanResult.Refused("Refresh fee.", retryable = true)
    PlanResult.Ok(SolanaSendPlan(id, index, net.network, asset, final, networkFee, rent, height, start))
}

internal const val SOL_PLAN = "sol_plan_"
internal val unanswered = OwnSends.Unanswered(TxMoves.NO_ANSWER_FROM, false)

internal fun SolanaClient.own(repo: WalletRepository) = OwnSends(repo, object : OwnSends.Chain<Unit> {
    override val planPrefix = SOL_PLAN
    override val unplannedRows = false
    override val negativeNeeds = 1
    override suspend fun verify(row: TxRow, planText: String): CheckedTx {
        val p = try { StoredSolana.decode(planText) } catch (_: Exception) { throw CoreFailure.SignedTxMismatch("plan") }
        val c = p.core
        if (p.network != net.network || c.from != repo.address || row.asset.chain != ChainKind.SOLANA ||
            c.mint != net.mints[row.asset] || c.amount.toBigInteger() != row.amount || c.to != row.counterparty ||
            row.direction != Direction.OUT || row.logIndex != -1L) throw CoreFailure.SignedTxMismatch("row")
        return CheckedTx.verified(net.network, c, row.hash, row.raw ?: throw CoreFailure.SignedTxMismatch("raw"))
    }

    override suspend fun sendFirst(tx: CheckedTx): OwnSends.First<Unit>? {
        ready()
        val result = when (pool.broadcast(tx)) {
            is BroadcastResult.Accepted -> OwnSends.Answer.Taken
            is BroadcastResult.Rejected -> OwnSends.Answer.Refused(true, "Invalid transaction")
            BroadcastResult.NoAnswer -> return null
        }
        return OwnSends.First(result) { emptyList() }
    }
    override suspend fun sendTo(provider: Unit, tx: CheckedTx): OwnSends.Answer? = null
}, Clock.System::nowMs)

class SolanaSendAdapter(private val client: SolanaClient, private val repo: WalletRepository) : SendAdapter<SolanaSendPlan> {
    override val chain = ChainKind.SOLANA
    private val own = client.own(repo)
    override fun knownHead() = client.knownHeight
    override fun stillValid(plan: SolanaSendPlan, nowMs: Long) =
        plan.lastHeight > knownHead() && Clock.System.monoMs() - plan.quotedAt in 0..35_000
    override suspend fun signAndStore(secret: WalletSecret, plan: SolanaSendPlan, nowMs: Long): Signed {
        require(plan.walletId == repo.walletId && plan.network == client.net.network && plan.from == repo.address)
        require(plan.asset.chain == chain && client.net.mints[plan.asset] == plan.core().mint)
        val signed = FlickCore.sign(secret, plan.network, plan.accountIndex, plan.core())
        own.storeSigned(signed, plan.asset, plan.to, plan.amount, plan.fee, plan.encode())
        return signed
    }
    override suspend fun verify(id: String, signed: Signed?, nowMs: Long) = own.checked(id, signed)
    override suspend fun broadcast(tx: CheckedTx, plan: SolanaSendPlan?, nowMs: Long) = own.broadcast(tx, unanswered)
}
