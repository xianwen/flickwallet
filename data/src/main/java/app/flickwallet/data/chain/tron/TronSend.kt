package app.flickwallet.data.chain.tron

import app.flickwallet.data.protocol.TronProfile
import app.flickwallet.data.protocol.TronProtocol
import app.flickwallet.data.protocol.Cost
import app.flickwallet.data.protocol.Prices
import app.flickwallet.data.protocol.Resources
import java.math.BigInteger
import app.flickwallet.core.ChainKind
import app.flickwallet.core.CorePlan
import app.flickwallet.core.FlickCore
import app.flickwallet.data.assembly.KeySigner
import app.flickwallet.data.store.WalletRepository
import app.flickwallet.core.Network
import app.flickwallet.core.Signed
import app.flickwallet.core.WalletSecret
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.rpc.BroadcastResult
import app.flickwallet.data.send.CheckedTx
import app.flickwallet.data.send.PlanExpired
import app.flickwallet.data.send.PlanResult
import app.flickwallet.data.send.SendAdapter
import app.flickwallet.data.send.SendPlan
import app.flickwallet.data.send.Validity

typealias TronSendInputs = TronProviders.Evidence.Quote

object TronRefusal {
    const val NOT_ENOUGH_TRX = "Not enough TRX for this amount and the fee."
    const val NOT_ENOUGH_TRX_FOR_FEE = "Not enough TRX for the fee."
    const val NOT_ENOUGH_USDT = "Not enough USDT."
    const val FEE_TOO_HIGH = "Fee too high right now."
    const val TO_SELF = "Your own address. Can't send."
    const val NO_ESTIMATE = "Fee unknown. Try again."
}

@ConsistentCopyVisibility
data class TronSendPlan private constructor(
    override val walletId: Long,
    override val accountIndex: Int,
    override val network: Network,
    override val from: String,
    override val to: String,
    override val asset: AssetId,
    override val amount: BigInteger,
    val token: String?,
    val feeLimitSun: Long,
    val refBlockNum: Long,
    val refBlockId: String,
    val timestampMs: Long,
    val expirationMs: Long,
    val bandwidthSun: Long,
    val energySun: Long,
    val activationSun: Long,
    val recipientActivated: Boolean,
    val reference: TronProviders.Evidence?,
) : SendPlan {
    override val chain get() = ChainKind.TRON
    override val fee: BigInteger get() = BigInteger.valueOf(bandwidthSun + energySun + activationSun)
    override val validity get() = Validity.UntilMs(expirationMs)
    override val replaces: String? get() = null

    val worstSun: Long get() = bandwidthSun + activationSun + if (token != null) feeLimitSun else energySun

    override fun core() = CorePlan.Tron(from, to, amount.longValueExact(), token, feeLimitSun, refBlockNum, refBlockId, timestampMs, expirationMs)

    companion object {
        const val VALIDITY_MS = TronProfile.VALIDITY_MS

        const val SIGN_MARGIN_MS = TronProfile.SIGN_MARGIN_MS

        const val TRX_BYTES = TronProfile.TRX_BYTES
        const val TRC20_BYTES = TronProfile.TRC20_BYTES

        const val ENERGY_MARGIN_PERCENT = TronProfile.ENERGY_MARGIN_PERCENT

        fun plan(inputs: TronSendInputs, amount: BigInteger?) =
            plan(checkNotNull(inputs.head.wallet?.repo?.tronIndex), inputs, amount)

        internal fun plan(accountIndex: Int, inputs: TronSendInputs, amount: BigInteger?): PlanResult<TronSendPlan> = try {
            val net = inputs.head.owner.net
            planOrThrow(inputs.walletId, accountIndex, net.network, net.usdt, inputs, amount)
        } catch (e: ArithmeticException) {
            PlanResult.Refused(TronRefusal.FEE_TOO_HIGH, e)
        }

        private fun planOrThrow(walletId: Long, accountIndex: Int, network: Network, usdtContract: String, inputs: TronSendInputs, amount: BigInteger?): PlanResult<TronSendPlan> {
            val i = inputs
            val prices = with(i.params) { Prices(energyFeeSun, bandwidthFeeSun, createAccountFeeSun, newAccountFeeSun) }
            if (!prices.valid) return PlanResult.Refused(TronRefusal.NO_ESTIMATE)
            if (i.to == i.from) return PlanResult.Refused(TronRefusal.TO_SELF)
            val limits = FlickCore.tronLimits()
            val usdt = i.asset == AssetId.USDT_TRON
            val resources = with(i.resources) { Resources(netLeft, freeNetLeft, energyLeft) }
            val cost = Cost.Estimate.calculate(usdt, i.recipientActivated, i.balanceSun, i.usdt, amount,
                prices, resources, i.energyUsed, limits.maxFeeLimitSun)
            if (cost is Cost.Refusal) return PlanResult.Refused(when (cost) {
                Cost.Refusal.UNKNOWN -> TronRefusal.NO_ESTIMATE
                Cost.Refusal.HIGH -> TronRefusal.FEE_TOO_HIGH
                Cost.Refusal.TOKEN -> TronRefusal.NOT_ENOUGH_USDT
                Cost.Refusal.NATIVE -> TronRefusal.NOT_ENOUGH_TRX
                Cost.Refusal.FEE -> TronRefusal.NOT_ENOUGH_TRX_FOR_FEE
            })
            check(cost is Cost.Estimate)
            val window = TronProtocol.window(limits.maxValidityMs)
            return PlanResult.Ok(
                TronSendPlan(
                    walletId = walletId, accountIndex = accountIndex, network = network, from = i.from, to = i.to, asset = i.asset,
                    amount = cost.units, token = if (usdt) usdtContract else null, feeLimitSun = cost.limit,
                    reference = i.head, refBlockNum = i.head.number, refBlockId = i.head.id, timestampMs = i.nowMs, expirationMs = i.nowMs + window,
                    bandwidthSun = cost.bandwidth, energySun = cost.energy, activationSun = cost.activation, recipientActivated = i.recipientActivated,
                ),
            )
        }
    }
}

class TronSendAdapter(private val tron: TronSync, private val walletId: Long) : SendAdapter<TronSendPlan> {
    override val chain get() = ChainKind.TRON

    override fun stillValid(plan: TronSendPlan, nowMs: Long) = tron.providers.canSign(plan, nowMs)

    internal class SignedReview private constructor(val session: TronSync, val plan: TronSendPlan,
        private val result: KeySigner<WalletRepository>, val account: WalletRepository) {
        val signed get() = result.delivery(account)
        val encodedPlan = TronPlanText.encode(plan.core(), plan.network)

        companion object {
            suspend fun store(adapter: TronSendAdapter, secret: WalletSecret, plan: TronSendPlan, nowMs: Long) = with(adapter) {
                require(plan.walletId == walletId) { "the plan is for another wallet" }
                require(plan.network == tron.providers.net.network) { "the plan is for another network" }
                val account = tron.signingAccount(plan)
                if (!stillValid(plan, nowMs)) throw PlanExpired()
                val command = checkNotNull(plan.reference).authorize(plan, account)
                val result = KeySigner.sign(secret, command) ?: throw PlanExpired()
                val review = SignedReview(tron, plan, result, account)
                TronSync.persist(review)
                review.signed
            }
        }
    }

    override suspend fun signAndStore(secret: WalletSecret, plan: TronSendPlan, nowMs: Long): Signed =
        SignedReview.store(this, secret, plan, nowMs)

    override suspend fun verify(id: String, signed: Signed?, nowMs: Long): CheckedTx? = tron.checked(walletId, id, signed)

    override suspend fun broadcast(tx: CheckedTx, plan: TronSendPlan?, nowMs: Long): BroadcastResult = tron.broadcast(tx)
}
