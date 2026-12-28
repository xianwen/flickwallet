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

class SolanaSendFlow(model: AppModel, scope: CoroutineScope, entry: WalletEntry, override val ownAddress: String, initial: AssetId) :
    ChainSendFlow<SolanaSendPlan>(model, scope, entry, ChainKind.SOLANA) {
    private val repo = WalletRepository(model.store, entry.id, checkWalletExists = true).also { it.address = ownAddress }
    private var chosen by mutableStateOf(initial)
    override val asset get() = chosen
    private var balances by mutableStateOf<Map<AssetId, BigInteger>>(emptyMap())
    val sol get() = balances[AssetId.SOL]
    override val balance get() = balances[asset] ?: BigInteger.ZERO
    override val amount get() = (parsed as? Money.Parsed.Ok)?.units?.takeIf { it.signum() > 0 && it.bitLength() <= 63 }
    override val overBalance get() = balances.containsKey(asset) && (amount ?: BigInteger.ZERO) > balance
    override val planError get() = loadError
    override val canReview get() = sendPlan() != null && !overBalance && !isOwnAddress
    var setupCost by mutableStateOf<BigInteger?>(null)
        private set
    private var plan by mutableStateOf<SolanaSendPlan?>(null)
    var loading by mutableStateOf(false)
        private set
    private var job: Job? = null
    private val cache = launch {
        val (previous, paid) = withContext(Dispatchers.IO) {
            repo.balances().mapValues { it.value.units } to repo.counterparties().filter { it.sentTo }.map { it.address }.toSet()
        }
        if (balances.isEmpty()) balances = previous
        sentTo = paid
    }

    override fun sendPlan() = plan?.takeIf { it.to == recipient && it.to == toText.trim() && it.asset == asset && it.amount == amount }
    override fun validate(text: String) = FlickCore.validateAddress(chain, model.coreNetwork, text)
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
        amountText = value
        isMax = false
        load()
    }
    fun max() = load(true)
    var retry by mutableStateOf<(() -> Unit)?>(null)
        private set

    var unreachable by mutableStateOf(false)
        private set

    override val readFailed: Boolean get() = unreachable


    private var lastMax = false

    override fun reload() = load(lastMax)

    private fun load(max: Boolean = false) {
        lastMax = max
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
                balances = result.first
                fee(null)
                when (val q = result.second) {
                    is PlanResult.Refused -> {
                        setupCost = q.setupCost
                        loadError = SendWords.of(q.reason)
                        if (q.retryable) retry = { load(max) }
                    }
                    is PlanResult.Ok -> {
                        if (max) {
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
                if (phase == null) load(max)
            }
            finally { if (isActive) loading = false }
        }
    }
    override fun amountLabel(units: BigInteger, asset: AssetId) = Money.reviewWithUnit(units, asset)
    override fun adapter() = SolanaSendAdapter(model.solw.client, repo)
    override fun onNothingSent(why: NothingSentReason) { if (why == NothingSentReason.EXPIRED) load(isMax) }
    override fun refreshAfterSend() { scope.launch { model.solw.solanaSync.refresh(entry.id) } }
    override fun close() { super.close(); job?.cancel(); cache.cancel() }
}
