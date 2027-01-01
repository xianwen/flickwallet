package app.flickwallet.model

import app.flickwallet.R
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.math.BigInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.flickwallet.core.AddressCheck
import app.flickwallet.core.ChainKind
import app.flickwallet.core.FlickCore
import app.flickwallet.data.chain.tron.TronSendAdapter
import app.flickwallet.data.chain.tron.TronSendInputs
import app.flickwallet.data.chain.tron.TronSendPlan
import app.flickwallet.data.chain.tron.TronSync
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.send.NothingSentReason
import app.flickwallet.data.send.PlanResult
import app.flickwallet.data.send.SendSession
import app.flickwallet.data.store.WalletEntry

import app.flickwallet.data.net.NetFailure
class TronSendFlow(model: AppModel, scope: CoroutineScope, entry: WalletEntry, val from: String, private val tron: TronSync, asset: AssetId) :
    ChainSendFlow<TronSendPlan>(model, scope, entry, ChainKind.TRON) {
    private var chosen by ReviewInput(asset.takeIf { it.chain == ChainKind.TRON } ?: AssetId.TRX) { reviewActions.retirePlan() }
    override val asset: AssetId get() = chosen
    var inputs by ReviewInput<TronSendInputs?>(null) { reviewActions.retirePlan() }
        private set

    private var loadJob: Job? = null

    fun start() {
        val order = model.tronOrder(entry.id)
        suspend fun read() = withContext(Dispatchers.IO) {
            try {
                tron.repository(entry.id, from).counterparties(ChainKind.TRON).filter { it.sentTo }.map { it.address }.toSet()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                emptySet()
            }
        }
        launch {
            sentTo = read()
            val resolved = withContext(Dispatchers.IO + order) {
                try {
                    tron.backfillSenders(entry.id, wait = true)
                    true
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            }
            if (resolved) sentTo = read()
        }
    }

    override fun selectAsset(a: AssetId) {
        if (a.chain != ChainKind.TRON || a == asset) return
        maxDraft.cancel()
        chosen = a
        isMax = false
        amountText = ""
        inputs = null
        load()
    }

    override fun validate(text: String): AddressCheck = FlickCore.validateAddress(ChainKind.TRON, model.coreNetwork, text.trim())

    override fun afterCheck() {
        inputs = null
        load()
    }

    fun setAmount(text: String) {
        amountText = text
        isMax = false
        replan()
    }

    override val ownAddress: String get() = from

    override fun addressOf(e: WalletEntry): String? = model.tronAddresses.value[e.id]

    override fun ownAddresses(): Collection<String> = model.tronAddresses.value.values

    override val amount: BigInteger? get() = (parsed as? Money.Parsed.Ok)?.units?.takeIf { it.signum() > 0 && it.bitLength() <= 63 }

    override val balance: BigInteger get() = inputs?.let { if (asset == AssetId.TRX) BigInteger.valueOf(it.balanceSun) else it.usdt } ?: BigInteger.ZERO

    var loadFailure by mutableStateOf<LoadFailure?>(null)
        private set

    override fun reload() = load()

    fun load() {
        loadJob?.cancel()
        val to = recipient ?: return
        val a = asset
        val fee = model.beginTronFee(entry.id)
        val token = when (a) {
            AssetId.TRX -> TronSync.Asset.TRX
            AssetId.USDT_TRON -> TronSync.Asset.USDT
            else -> return
        }
        loadJob = launch {
            loadError = null
            loadFailure = null
            val result = networkCheck { withContext(Dispatchers.IO) { runCatching { fee.load(token, to) { model.online.value } } } }
            result
                .onSuccess { if (recipient == to && asset == a) inputs = it }
                .onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    loadFailure = loadFailureOf(e, model.online.value)
                    loadError = loadFailure?.let(::loadErrorText)
                }
            replan()
            if (result.isFailure) {
                delay(LOAD_RETRY_MS)
                if (loadError != null && phase == null) load()
                return@launch
            }
            val held = inputs ?: return@launch
            held.head.awaitReload(REFRESH_BEFORE_MS)
            while (phase != null) delay(1_000)
            if (inputs === held) load()
        }
    }

    private data class Key(val inputs: TronSendInputs?, val amount: BigInteger?)

    private class Plans(val request: DraftMax.Request, val key: Key, val forAmount: PlanResult<TronSendPlan>?, val forMax: PlanResult<TronSendPlan>)

    private var plans by ReviewInput<Plans?>(null) { reviewActions.retirePlan() }
    internal val maxAction get() = maxDraft.action

    private val session = SendSession<Plans>(CoroutineScope(scope.coroutineContext + Dispatchers.Main.immediate)) {
        plans = it
        if (it != null && current() === it) it.request.publish(it.forMax) { refusal -> refusal.refusal.text() }
    }

    private fun key() = Key(inputs, amount)

    val planning: Boolean get() = session.busy || (inputs != null && plans?.key != key())

    private fun replan() {
        maxDraft.cancel()
        val k = key()
        val i = k.inputs
        if (i == null || recipient == null || i.to != recipient) {
            session.replan(null)
            return
        }
        val request = maxDraft.begin { units ->
            setAmount(Money.input(units, asset))
            isMax = true
        }
        session.replan {
            Plans(request, k, k.amount?.let { TronSendPlan.plan(i, it) }, TronSendPlan.plan(i, null))
        }
    }

    private fun current(): Plans? = plans?.takeIf { it.key == key() }

    override fun sendPlan(): TronSendPlan? = (current()?.forAmount as? PlanResult.Ok)?.plan

    override val planError: String?
        get() {
            if (recipient == null || amount == null) return null
            val r = current()?.forAmount as? PlanResult.Refused ?: return null
            return r.refusal.text()
        }

    fun max() = maxAction.click()

    override val overBalance: Boolean get() = inputs != null && amount?.let { it > balance } == true

    override val canReview: Boolean get() = recipient != null && amount != null && !overBalance && sendPlan() != null

    override fun amountLabel(units: BigInteger, asset: AssetId): String = Money.reviewWithUnit(units, asset)

    override fun adapter() = TronSendAdapter(tron, entry.id)

    override fun onNothingSent(why: NothingSentReason) {
        if (why == NothingSentReason.EXPIRED) load()
    }

    override fun refreshAfterSend() = model.refreshTron(entry.id)

    override fun close() {
        super.close()
        loadJob?.cancel()
        session.cancel()
    }

    companion object {
        const val REFRESH_BEFORE_MS = 4 * 60_000L

        val OFFLINE: String get() = AppText(R.string.load_offline)

        val NO_SERVER: String get() = AppText(R.string.tron_no_server)

        val BUSY: String get() = AppText(R.string.tron_busy)

        val FAILED: String get() = AppText(R.string.tron_fee_failed)

        enum class LoadFailure { OFFLINE, NO_SERVER, BUSY, BAD_ANSWER }

        fun loadFailureOf(e: Throwable, online: Boolean): LoadFailure = when {
            !online -> LoadFailure.OFFLINE
            e is NetFailure.RateLimited -> LoadFailure.BUSY
            e is NetFailure.Malformed -> LoadFailure.BAD_ANSWER
            e is NetFailure -> LoadFailure.NO_SERVER
            else -> LoadFailure.BAD_ANSWER
        }

        fun loadErrorText(f: LoadFailure): String = when (f) {
            LoadFailure.OFFLINE -> OFFLINE
            LoadFailure.NO_SERVER -> NO_SERVER
            LoadFailure.BUSY -> BUSY
            LoadFailure.BAD_ANSWER -> FAILED
        }
    }
}
