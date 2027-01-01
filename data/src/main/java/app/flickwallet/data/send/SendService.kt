package app.flickwallet.data.send

import java.math.BigInteger
import app.flickwallet.core.CoreFailure
import app.flickwallet.core.FlickCore
import app.flickwallet.core.SendRequest
import app.flickwallet.core.SignedTx
import app.flickwallet.core.WalletSecret
import app.flickwallet.data.eth.EvmSendReads
import app.flickwallet.data.model.BnbNetwork
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.Hex
import app.flickwallet.data.rpc.BroadcastResult
import app.flickwallet.data.rpc.RpcException
import app.flickwallet.data.rpc.RpcResult
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.data.store.WalletRepository

import app.flickwallet.data.live.DropRules
import app.flickwallet.data.model.EvmNetwork
import app.flickwallet.data.rpc.RpcCodec
import app.flickwallet.data.sync.RpcLane
data class SendQuote(
    val recipientIsContract: Boolean,
    val baseFee: BigInteger,
    val options: List<FeeOption>,
    val nonce: Long,
    val replaces: TxRow?,
    val speedUp: Boolean = false,
)

sealed interface QuoteResult {
    data class Ok(val quote: SendQuote) : QuoteResult
    data class WouldFail(val refusal: SendRefusal) : QuoteResult
    data class Unavailable(val rateLimitedUntilMs: Long?) : QuoteResult

    data object FeeOverLimit : QuoteResult
}

class SendService internal constructor(private val reads: EvmSendReads, private val pool: RpcLane, private val repo: WalletRepository, private val from: String) {

    private fun quantityOf(v: JsonValue?): java.math.BigInteger? {
        val s = (v as? JsonValue.Str)?.value ?: return null
        if (!s.startsWith("0x")) return null
        val d = s.substring(2)
        if (!d.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        return if (d.isEmpty()) java.math.BigInteger.ZERO else java.math.BigInteger(d, 16)
    }

    suspend fun quote(account: String, asset: AssetId, to: String, amount: BigInteger): QuoteResult {
        val token = reads.net.tokenContract(asset)
        if (asset != net.native && token == null) return QuoteResult.WouldFail(SendRefusal.NotOnNetwork(asset))
        val data = try {
            if (token == null) ByteArray(0) else FlickCore.erc20TransferCalldata(to, amount)
        } catch (e: CoreFailure) {
            return QuoteResult.WouldFail(SendRefusal.InvalidAmount)
        }
        val target = token ?: to
        val value = if (token == null) amount else BigInteger.ZERO
        val calls = listOf(
            reads.codeCall(to),
            reads.feeHistoryCall(),
            reads.estimateGasCall(account, target, value, data),
            reads.nonceCall(account, "pending"),
            reads.nonceCall(account, "latest"),
        )
        val r = try {
            pool.batch(calls)
        } catch (e: RpcException.AllBackingOff) {
            return QuoteResult.Unavailable(e.nextTryAtMs)
        } catch (_: RpcException) {
            return QuoteResult.Unavailable(null)
        }
        val code = (r[0] as? RpcResult.Ok)?.value?.stringOrNull ?: return QuoteResult.Unavailable(null)
        val history = (r[1] as? RpcResult.Ok)?.value ?: return QuoteResult.Unavailable(null)
        val estimate = when (val e = r[2]) {
            is RpcResult.Ok -> (quantityOf(e.value) ?: return QuoteResult.Unavailable(null)).let { if (it.bitLength() < 63) it.toLong() else return QuoteResult.FeeOverLimit }
            is RpcResult.Err -> return if (e.code == RpcCodec.MISSING_RESULT) QuoteResult.Unavailable(null) else QuoteResult.WouldFail(SendRefusal.WouldRevert(e.message))
        }
        val pendingNonce = DropRules.nonce(r[3]) ?: return QuoteResult.Unavailable(null)
        val latestNonce = DropRules.nonce(r[4]) ?: return QuoteResult.Unavailable(null)
        val baseFees = runCatching { history["baseFeePerGas"].arr.map { requireNotNull(quantityOf(it)) } }.getOrNull()
            ?.takeIf { it.isNotEmpty() } ?: return QuoteResult.Unavailable(null)
        val rewards = runCatching { history["reward"].arr.map { row -> row.arr.map { requireNotNull(quantityOf(it)) } } }.getOrNull()
            ?: return QuoteResult.Unavailable(null)
        val baseFee = baseFees.last()

        val unsent = repo.reusable(latestNonce, net.native.chain).firstOrNull()
        val localNext = repo.watched(net.native.chain).mapNotNull { it.nonce }.maxOrNull()?.plus(1) ?: 0
        val nonce = unsent?.nonce ?: maxOf(latestNonce, pendingNonce, localNext)
        val old = unsent?.let { OldFees(it.maxFee ?: BigInteger.ZERO, it.maxPriority ?: BigInteger.ZERO) }
        val gasLimit = FeeMath.gasLimit(estimate)
        val options = FeeMath.options(baseFee, rewards, gasLimit, old, if (net === BnbNetwork) null else FeeMath.gasUsedRatios(history))
        if (FeeMath.overHardCaps(gasLimit, options)) return QuoteResult.FeeOverLimit
        return QuoteResult.Ok(SendQuote(code.length > 2, baseFee, options, nonce, unsent))
    }

    suspend fun speedUpQuote(row: TxRow): SpeedUpQuote {
        val stored = repo.ownSend(row.hash) ?: return SpeedUpQuote.NotPending
        val nonce = stored.nonce
        if (stored.status != TxStatus.PENDING || nonce == null || stored.direction != Direction.OUT) return SpeedUpQuote.NotPending
        val to = stored.counterparty ?: return SpeedUpQuote.NotPending
        val token = reads.net.tokenContract(stored.asset)
        if (stored.asset != net.native && token == null) return SpeedUpQuote.NotPending
        val data = try {
            if (token == null) ByteArray(0) else FlickCore.erc20TransferCalldata(to, stored.amount)
        } catch (_: CoreFailure) {
            return SpeedUpQuote.NotPending
        }
        val calls = listOf(
            reads.codeCall(to),
            reads.feeHistoryCall(),
            reads.estimateGasCall(from, token ?: to, if (token == null) stored.amount else BigInteger.ZERO, data),
            reads.receiptCall(stored.hash),
            reads.nonceCall(from, "latest"),
            reads.ethBalanceCall(from),
        )
        val r = try {
            pool.batch(calls)
        } catch (e: RpcException.AllBackingOff) {
            return SpeedUpQuote.Unavailable(e.nextTryAtMs)
        } catch (_: RpcException) {
            return SpeedUpQuote.Unavailable(null)
        }
        val receipt = (r[3] as? RpcResult.Ok)?.value ?: return SpeedUpQuote.Unavailable(null)
        val latest = DropRules.nonce(r[4]) ?: return SpeedUpQuote.Unavailable(null)
        if (!Stuck.canSpeedUp(stored, receiptFound = !receipt.isNull, latestNonce = latest)) return SpeedUpQuote.Done(ownReceipt = !receipt.isNull)
        val code = (r[0] as? RpcResult.Ok)?.value?.stringOrNull ?: return SpeedUpQuote.Unavailable(null)
        val history = (r[1] as? RpcResult.Ok)?.value ?: return SpeedUpQuote.Unavailable(null)
        val ethWei = (r[5] as? RpcResult.Ok)?.value?.let { runCatching { reads.parseUint(it) }.getOrNull() } ?: return SpeedUpQuote.Unavailable(null)
        val estimate = quantityOf((r[2] as? RpcResult.Ok)?.value)?.takeIf { it.bitLength() < 63 }?.toLong()
        val gasLimit = maxOf(estimate?.let(FeeMath::gasLimit) ?: 0L, stored.gasLimit ?: 0L)
        if (gasLimit <= 0L) return SpeedUpQuote.Unavailable(null)
        val baseFees = runCatching { history["baseFeePerGas"].arr.map { requireNotNull(quantityOf(it)) } }.getOrNull()
            ?.takeIf { it.isNotEmpty() } ?: return SpeedUpQuote.Unavailable(null)
        val rewards = runCatching { history["reward"].arr.map { rw -> rw.arr.map { requireNotNull(quantityOf(it)) } } }.getOrNull()
            ?: return SpeedUpQuote.Unavailable(null)
        val baseFee = baseFees.last()
        val options = FeeMath.options(baseFee, rewards, gasLimit, OldFees(stored.maxFee ?: BigInteger.ZERO, stored.maxPriority ?: BigInteger.ZERO), if (net === BnbNetwork) null else FeeMath.gasUsedRatios(history))
        if (FeeMath.overHardCaps(gasLimit, options)) return SpeedUpQuote.OverLimit
        val others = repo.activity().filter { it.hash != stored.hash }
        val spendable = FeeMath.spendableForSend(net.native, ethWei, others)
        val need = options.last().maxCost + if (stored.asset == net.native) stored.amount else BigInteger.ZERO
        if (need > spendable) return SpeedUpQuote.NoEth
        return SpeedUpQuote.Ok(SendQuote(code.length > 2, baseFee, options, nonce, stored, speedUp = true))
    }

    suspend fun signAndStore(secret: WalletSecret, accountIndex: Int, asset: AssetId, to: String, amount: BigInteger, quote: SendQuote, option: FeeOption, nowMs: Long): SignedTx {
        return SignedWrite.sign(this, secret, accountIndex, asset, to, amount, quote, option, nowMs)
    }

    internal class SignedWrite private constructor(
        private val target: WalletRepository, private val from: String, private val signed: TxRow,
        val supersedes: String?, val speedUp: Boolean,
    ) {
        private var applied = false
        @Synchronized fun consume(repo: WalletRepository): TxRow {
            check(!applied && target === repo && repo.address.equals(from, ignoreCase = true))
            applied = true
            return signed.copy(raw = checkNotNull(signed.raw).copyOf())
        }

        companion object {
            suspend fun sign(service: SendService, secret: WalletSecret, accountIndex: Int, asset: AssetId, to: String,
                amount: BigInteger, quote: SendQuote, option: FeeOption, nowMs: Long,
            ): SignedTx {
                val token = if (asset == service.net.native) null else service.reads.net.tokenContract(asset) ?: throw CoreFailure.UnknownToken()
                val request = SendRequest(
                    chainId = service.reads.net.chainId, nonce = quote.nonce,
                    maxFeePerGas = option.maxFeePerGas, maxPriorityFeePerGas = option.maxPriorityFeePerGas,
                    gasLimit = option.gasLimit, from = service.from, to = to, amount = amount, token = token,
                )
                val signed = when (service.net) {
                    BnbNetwork -> FlickCore.signBnb(secret, service.net.network, accountIndex, request)
                    is app.flickwallet.data.model.EthNetwork -> FlickCore.sign(secret, service.net.network, accountIndex, request)
                }
                val command = SignedWrite(service.repo, service.from,
                    TxRow(
                        hash = signed.hash, direction = Direction.OUT, asset = asset, counterparty = to, amount = amount,
                        status = TxStatus.SIGNED, nonce = quote.nonce, raw = signed.raw.copyOf(), maxFee = option.maxFeePerGas,
                        maxPriority = option.maxPriorityFeePerGas, gasLimit = option.gasLimit, createdAt = nowMs, updatedAt = nowMs,
                        pendingFeeEstimate = option.expectedCost,
                    ),
                    supersedes = quote.replaces?.hash,
                    speedUp = quote.speedUp,
                )
                service.repo.storeSigned(command)
                return signed
            }
        }
    }

    suspend fun broadcast(signed: SignedTx, nowMs: Long, restoreTo: TxStatus = TxStatus.UNSEEN): BroadcastResult =
        sendChecked(checkFirst(signed, nowMs), nowMs, rebroadcast = false, restoreTo = restoreTo)

    internal suspend fun checkFirst(signed: SignedTx, nowMs: Long): CheckedTx {
        val row = repo.ownSend(signed.hash)?.takeIf { it.asset.chain == net.native.chain } ?: throw CoreFailure.SignedTxMismatch("row")
        return guarded(row, nowMs) { BroadcastGuard.check(reads.net, from, row, signed) }
    }

    internal suspend fun checkStored(hash: String, nowMs: Long): CheckedTx? {
        return when (
            val c = Rebroadcast.check(
                reread = { repo.ownSend(hash)?.takeIf { it.asset.chain == net.native.chain } }, open = TxMoves.UNSENT,
                verify = { BroadcastGuard.check(reads.net, from, it) },
                reject = { repo.updateStatus(it.hash, TxStatus.REJECTED, nowMs, error = BroadcastGuard.MISMATCH_ERROR, onlyFrom = TxMoves.MISMATCH_FROM) },
            )
        ) {
            is Rebroadcast.Check.Ready -> c.tx
            Rebroadcast.Check.NotOpen -> null
            is Rebroadcast.Check.Mismatch -> throw c.failure
        }
    }

    internal suspend fun sendChecked(tx: CheckedTx, nowMs: Long, rebroadcast: Boolean, restoreTo: TxStatus = TxStatus.UNSEEN): BroadcastResult {
        require(tx.chain == net.native.chain)
        return record(SignedTx(tx.hash, tx.raw), pool.broadcast(tx), nowMs, rebroadcast = rebroadcast, restoreTo = restoreTo)
    }

    val net: EvmNetwork get() = reads.net

    suspend fun rebroadcast(row: TxRow, nowMs: Long): BroadcastResult? {
        val tx = checkStored(row.hash, nowMs) ?: return null
        return sendChecked(tx, nowMs, rebroadcast = true)
    }

    private suspend fun guarded(row: TxRow, nowMs: Long, check: () -> CheckedTx): CheckedTx = try {
        check()
    } catch (e: CoreFailure) {
        repo.updateStatus(row.hash, TxStatus.REJECTED, nowMs, error = BroadcastGuard.MISMATCH_ERROR, onlyFrom = TxMoves.MISMATCH_FROM)
        throw e
    }

    private suspend fun record(signed: SignedTx, r: BroadcastResult, nowMs: Long, rebroadcast: Boolean, restoreTo: TxStatus = TxStatus.UNSEEN): BroadcastResult {
        val open = TxMoves.UNSENT
        return when (r) {
            is BroadcastResult.Accepted -> r.also { repo.updateStatus(signed.hash, TxStatus.PENDING, nowMs, onlyFrom = TxMoves.ACCEPTED_FROM) }
            is BroadcastResult.Rejected ->
                if (rebroadcast && nonceTaken(r.message)) {
                    BroadcastResult.NoAnswer
                } else {
                    r.also { repo.rejectReplacement(signed.hash, nowMs, r.message, open, restoreTo) }
                }
            BroadcastResult.NoAnswer -> r.also { repo.updateStatus(signed.hash, TxStatus.UNSEEN, nowMs, onlyFrom = TxMoves.NO_ANSWER_FROM) }
        }
    }

    private fun nonceTaken(message: String): Boolean {
        val m = message.lowercase()
        return "nonce too low" in m || "underpriced" in m || "already known" in m || "known transaction" in m || "already imported" in m
    }
}
