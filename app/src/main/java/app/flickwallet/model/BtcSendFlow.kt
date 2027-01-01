package app.flickwallet.model

import app.flickwallet.data.store.WalletRules
import app.flickwallet.R
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.math.BigDecimal
import java.math.BigInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.flickwallet.core.AddressCheck
import app.flickwallet.core.BtcPlan
import app.flickwallet.core.CoreFailure
import app.flickwallet.core.FlickCore
import app.flickwallet.data.btc.BtcSendAdapter
import app.flickwallet.data.btc.BtcSendPlan
import app.flickwallet.data.btc.BtcSpendable
import app.flickwallet.data.send.PlanResult
import app.flickwallet.data.send.SendSession
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.PriceRow
import app.flickwallet.data.store.WalletEntry

import app.flickwallet.core.ChainKind
import app.flickwallet.data.price.PricePair
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxStatus
class BtcSendFlow(model: AppModel, scope: CoroutineScope, entry: WalletEntry) : ChainSendFlow<BtcSendPlan>(model, scope, entry, ChainKind.BTC) {
    companion object {
        private val MAX_SAT: BigInteger = BigInteger.valueOf(2_100_000_000_000_000L)

        val NO_SERVER: String get() = AppText(R.string.btc_no_server)
    }

    enum class Tier(val target: Int, private val labelId: Int, private val timeId: Int, private val spokenId: Int) {
        SLOW(6, R.string.speed_slow, R.string.wait_1_hour, R.string.wait_1_hour_spoken),
        NORMAL(3, R.string.speed_normal, R.string.wait_30_min, R.string.wait_30_min_spoken),
        FAST(1, R.string.speed_fast, R.string.wait_10_min, R.string.wait_10_min_spoken),
        ;

        val label: String get() = AppText(labelId)
        val time: String get() = AppText(timeId)
        val timeSpoken: String get() = AppText(spokenId)
    }

    override val asset: AssetId get() = AssetId.BTC

    var tier: Tier by ReviewInput(Tier.NORMAL) {
        reviewActions.retirePlan()
        val held = current()
        if (held == null) replan() else beginMax().publish(held.forMax[tier], ::refusalText)
    }
    var tierMovedFrom by mutableStateOf<Tier?>(null)
    var spendable by ReviewInput<BtcSpendable?>(null) { reviewActions.retirePlan() }
        private set
    var price by mutableStateOf<PriceRow?>(null)

    private var loadJob: kotlinx.coroutines.Job? = null

    override fun reload() = load()

    fun load() {
        loadJob?.cancel()
        val fee = model.btcw.btcSync.fee(entry.id)
        loadJob = launch {
            loadError = null
            val result = networkCheck { withContext(Dispatchers.IO) { runCatching { model.btc.spendable(entry) } } }
            result.exceptionOrNull()?.let { if (it is kotlinx.coroutines.CancellationException) throw it }
            result
                .onSuccess { spendable = it }
                .onFailure { loadError = if (model.online.value) NO_SERVER else AppText(R.string.load_offline) }
            val failure = result.exceptionOrNull()
            if (failure == null) fee(null) else if (model.online.value) fee(failure.message ?: failure.javaClass.simpleName)
            replan()
            price = withContext(Dispatchers.IO) { runCatching { model.prices.current(PricePair.BTC_USD) }.getOrNull() }
            sentTo = withContext(Dispatchers.IO) {
                runCatching {
                    model.btc.repository(entry)?.activity(500).orEmpty()
                        .filter { it.direction == Direction.OUT && it.status != TxStatus.REJECTED }
                        .mapNotNull { it.counterparty }.toSet()
                }.getOrDefault(emptySet())
            }
            if (result.isFailure) {
                kotlinx.coroutines.delay(LOAD_RETRY_MS)
                if (loadError != null && phase == null) load()
            }
        }
    }

    override fun validate(text: String): AddressCheck = FlickCore.validateBtcAddress(model.coreNetwork, linkAddress(text))

    override fun afterCheck() = replan()

    override fun paste(raw: String) {
        val t = raw.trim()
        if (t.lowercase().startsWith("bitcoin:")) {
            val amount = Regex("[?&]amount=([0-9.]+)").find(t)?.groupValues?.get(1)
            if (amount != null) setAmount(amount)
            setTo(linkAddress(t))
        } else {
            setTo(t)
        }
    }

    private fun linkAddress(t: String): String = t.trim().let { if (it.lowercase().startsWith("bitcoin:")) it.substring(8).substringBefore('?') else it }

    fun setAmount(text: String) {
        amountText = text
        isMax = false
        replan()
    }

    override val ownAddress: String? get() = addressOf(entry)

    override fun addressOf(e: WalletEntry): String? = model.btcReceive.value?.get(e.id)

    override fun ownAddresses(): Collection<String> = model.btcOwn.value?.keys.orEmpty() + listOfNotNull(entry.btcAddress)

    override fun isOwn(address: String): Boolean = ownerId(address) == entry.id || super.isOwn(address)

    override fun walletAt(address: String): WalletEntry? =
        WalletRules.ownWalletAt(address, model.walletList.value, model.btcOwn.value) ?: super.walletAt(address)

    private fun ownerId(address: String): Long? = WalletRules.btcOwnerOf(address, model.btcOwn.value)


    override val amount: BigInteger? get() = (parsed as? Money.Parsed.Ok)?.units?.takeIf { it.signum() > 0 && it <= MAX_SAT }

    override val balance: BigInteger get() = BigInteger.valueOf(spendable?.coins?.sumOf { it.valueSat } ?: 0L)
    override val overBalance: Boolean get() = amount?.let { it > balance } == true

    fun rate(t: Tier): Long? = rateFrom(spendable, t)

    private fun rateFrom(s: BtcSpendable?, t: Tier): Long? {
        val rates = s?.feeRates ?: return null
        val r = rates.filterKeys { it <= t.target }.maxByOrNull { it.key }?.value ?: rates.minByOrNull { it.key }?.value ?: return null
        return kotlin.math.ceil(r).toLong().coerceAtLeast(1)
    }

    private data class Inputs(val to: String?, val amountSat: Long?, val spendable: BtcSpendable?)

    private class Plans(val request: DraftMax.Request, val inputs: Inputs, val forAmount: Map<Tier, PlanResult<BtcSendPlan>>, val forMax: Map<Tier, PlanResult<BtcSendPlan>>)

    private var plans by ReviewInput<Plans?>(null) { reviewActions.retirePlan() }

    private val session = SendSession<Plans>(CoroutineScope(scope.coroutineContext + Dispatchers.Main.immediate)) {
        plans = it
        if (it != null && current() === it) it.request.publish(it.forMax[tier], ::refusalText)
    }

    private fun inputs() = Inputs(recipient, amount?.takeIf { it <= MAX_SAT }?.longValueExact(), spendable)

    val planning: Boolean get() = session.busy || plans?.inputs != inputs()

    private fun beginMax() = maxDraft.begin { units ->
        setAmount(Money.input(units, asset))
        isMax = true
    }

    internal val maxAction get() = maxDraft.action

    private fun replan() {
        maxDraft.cancel()
        val i = inputs()
        val to = i.to
        val s = i.spendable
        if (to == null || s == null) {
            session.replan(null)
            return
        }
        val e = entry
        val network = model.coreNetwork
        val rates = Tier.entries.associateWith { rateFrom(s, it) }
        val request = beginMax()
        session.replan {
            fun planAll(amountSat: Long?) = Tier.entries.mapNotNull { t -> rates[t]?.let { r -> t to BtcSendPlan.plan(e, network, s, to, amountSat, r) } }.toMap()
            Plans(request, i, if (i.amountSat != null) planAll(i.amountSat) else emptyMap(), planAll(null))
        }
    }

    private fun current(): Plans? = plans?.takeIf { it.inputs == inputs() }

    private fun held(t: Tier, max: Boolean): PlanResult<BtcSendPlan>? = current()?.let { if (max) it.forMax[t] else it.forAmount[t] }

    fun plan(t: Tier = tier, max: Boolean = isMax): BtcPlan? = sendPlan(t, max)?.plan

    fun sendPlan(t: Tier, max: Boolean = isMax): BtcSendPlan? = (held(t, max) as? PlanResult.Ok)?.plan

    override val planError: String?
        get() {
            if (recipient == null || amount == null || rate(tier) == null) return null
            val r = held(tier, isMax) as? PlanResult.Refused ?: return null
            return refusalText(r)
        }

    private fun refusalText(r: PlanResult.Refused): String =
        when (val e = r.cause) {
            is CoreFailure.InsufficientFunds -> AppText(R.string.btc_not_enough)
            is CoreFailure.AmountTooSmall -> AppText(R.string.btc_too_small)
            else -> e?.message ?: r.refusal.text()
        }

    fun max() = maxAction.click()

    fun amountFor(t: Tier): BigInteger? = if (isMax) plan(t)?.let { BigInteger.valueOf(it.amountSat) } else amount

    override val canReview: Boolean get() = recipient != null && amount != null && !overBalance && spendable != null && plan() != null

    fun usd(sat: BigInteger): BigDecimal? {
        if (!model.net.showUsd) return null
        val answer = HomeFormat.usableAnswer(price, System.currentTimeMillis()) ?: return null
        return Money.usdValue(sat, AssetId.BTC, answer)
    }

    override fun sendPlan(): BtcSendPlan? = sendPlan(tier)

    override fun amountLabel(units: BigInteger, asset: AssetId): String = Money.exactWithUnit(units, asset)

    override fun adapter() = BtcSendAdapter(model.btc, entry)

    override fun refreshAfterSend() = model.refreshBtc(entry.id)

    override fun close() {
        super.close()
        session.cancel()
    }
}
