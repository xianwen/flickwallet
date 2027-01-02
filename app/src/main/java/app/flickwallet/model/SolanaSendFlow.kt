package app.flickwallet.model

import app.flickwallet.R
import androidx.compose.runtime.*
import java.math.BigInteger
import kotlinx.coroutines.*
import app.flickwallet.core.*
import app.flickwallet.data.chain.solana.*
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.send.*
import app.flickwallet.data.store.*
import app.flickwallet.data.sync.launchOutstanding

class SolanaSendFlow(model: AppModel, scope: CoroutineScope, entry: WalletEntry, override val ownAddress: String, initial: AssetId) :
    ChainSendFlow<SolanaSendPlan>(model, scope, entry, ChainKind.SOLANA) {
    private val repo = WalletRepository(model.store, entry.id, checkWalletExists = true).also { it.address = ownAddress }
    private var chosen by ReviewInput(initial) { reviewActions.retirePlan() }
    override val asset get() = chosen
    private var balances by ReviewInput<Map<AssetId, BigInteger>>(emptyMap()) { reviewActions.retirePlan() }
    val sol get() = balances[AssetId.SOL]
    override val balance get() = balances[asset] ?: BigInteger.ZERO
    override val amount get() = (parsed as? Money.Parsed.Ok)?.units?.takeIf { it.signum() > 0 && it.bitLength() <= 63 }
    override val overBalance get() = balances.containsKey(asset) && (amount ?: BigInteger.ZERO) > balance
    override val planError get() = loadError
    override val canReview get() = sendPlan() != null && !overBalance && !isOwnAddress
    var setupCost by mutableStateOf<BigInteger?>(null)
        private set
    private var plan by ReviewInput<SolanaSendPlan?>(null) { reviewActions.retirePlan() }
    var loading by mutableStateOf(false)
        private set

    override val checking: Boolean get() = loading
    private var job: Job? = null
    private val cache = launch {
        val (previous, paid) = withContext(Dispatchers.IO) {
            repo.balances().mapValues { it.value.units } to repo.counterparties(ChainKind.SOLANA).filter { it.sentTo }.map { it.address }.toSet()
        }
        if (balances.isEmpty()) balances = previous
        sentTo = paid
    }

    override fun sendPlan() = plan?.takeIf { it.to == recipient && it.to == toText.trim() && it.asset == asset && it.amount == amount }
    override fun validate(text: String) = FlickCore.validateAddress(chain, model.coreNetwork, text)
    override fun recipientEdited() {
        job?.cancel()
        isMax = false
        loading = false
        retry = null
        plan = null
    }
    override fun afterCheck() = load()
    override fun addressOf(e: WalletEntry) = model.solanaAddresses.value[e.id]
    override fun ownAddresses() = model.solanaAddresses.value.values
    override fun selectAsset(a: AssetId) {
        if (a == chosen || a.chain != chain) return
        chosen = a
        setAmount("")
    }
    private var bound = false
    fun prefill(value: String?) {
        if (bound) return
        bound = true
        if (value != null && amountText.isEmpty()) setAmount(value)
    }
    fun setAmount(value: String) {
        maxDraft.cancel()
        amountText = value
        isMax = false
        load()
    }
    internal val maxAction get() = maxDraft.request.action(
        recipient != null && !isOwnAddress && balance.signum() > 0,
    ) { load(true) }
    var retry by mutableStateOf<(() -> Unit)?>(null)
        private set

    var unreachable by mutableStateOf(false)
        private set

    override val readFailed: Boolean get() = unreachable


    override fun reload() {
        if (isMax && !maxDraft.request.requested) maxAction.click() else load(maxDraft.request.requested)
    }

    private fun load(max: Boolean = false) {
        val draft = maxDraft.request
        retry = null
        job?.cancel()
        plan = null
        setupCost = null
        loadError = null
        unreachable = false
        loading = false
        val to = recipient?.takeIf { it == toText.trim() && !isOwnAddress } ?: return
        val selected = asset
        val requested = amount
        if (!max && requested == null) return
        loading = true
        val fee = model.solw.solanaSync.fee(entry.id)
        job = launch {
            delay(300)
            try {
                val client = model.solw.client
                val result = withContext(Dispatchers.IO) {
                    val b = client.accounts(ownAddress, own = true)
                    b.balances to client.quote(entry.id, entry.accountIndex ?: 0, ownAddress, to, selected, if (max) null else requested, b)
                }
                if (!draft.current) return@launch
                balances = result.first
                fee(null)
                when (val q = result.second) {
                    is PlanResult.Refused -> {
                        setupCost = q.setupCost
                        loadError = q.refusal.text()
                        if (q.retryable) retry = { if (draft.current) load(max) }
                        else if (max) maxDraft.cancel()
                    }
                    is PlanResult.Ok -> {
                        if (max) draft.complete {
                            amountText = Money.input(q.plan.amount, selected)
                            isMax = true
                        }
                        setupCost = q.plan.rent.takeIf { it.signum() > 0 }
                        plan = q.plan
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (model.online.value) fee(e.message ?: e.javaClass.simpleName)
                unreachable = true
                loadError = AppText(R.string.sol_fee_unavailable)
                loading = false
                delay(LOAD_RETRY_MS)
                if (draft.current && phase == null) load(max)
            }
            finally { if (isActive) loading = false }
        }
    }
    override fun amountLabel(units: BigInteger, asset: AssetId) = Money.reviewWithUnit(units, asset)
    override fun adapter() = SolanaSendAdapter(model.solw.client, repo)
    override fun onNothingSent(why: NothingSentReason) { if (why == NothingSentReason.EXPIRED) reload() }
    override fun refreshAfterSend() {
        launchOutstanding(scope, if (model.solw.syncStarted) listOf(model.solw.solanaSync) else emptyList()) {
            model.solw.solanaSync.refresh(entry.id)
        }
    }
    override fun close() { super.close(); job?.cancel(); cache.cancel() }
}
