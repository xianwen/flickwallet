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
import app.flickwallet.core.CoreFailure
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.rpc.BroadcastResult
import app.flickwallet.data.send.LookAlike
import app.flickwallet.data.send.NothingSentReason
import app.flickwallet.data.send.SendAdapter
import app.flickwallet.data.send.SendPipeline
import app.flickwallet.data.send.SendPlan
import app.flickwallet.data.send.SessionGuard
import app.flickwallet.data.send.SignOutcome
import app.flickwallet.data.store.WalletEntry

import app.flickwallet.core.WalletSecret
import app.flickwallet.core.security.VaultException
import app.flickwallet.core.security.VaultKey
import app.flickwallet.data.send.SendKeys
interface OpenSend {
    val chain: ChainKind
    val walletId: Long
    val signed: Boolean

    val readFailed: Boolean

    val checking: Boolean

    fun close()
}

sealed class ChainSendFlow<P : SendPlan>(
    protected val model: AppModel,
    protected val scope: CoroutineScope,
    val entry: WalletEntry,
    final override val chain: ChainKind,
) : OpenSend {
    sealed interface Phase {
        data object Signing : Phase
        data class Sent(val txid: String) : Phase
        data class Failed(val message: String) : Phase
    }

    abstract val asset: AssetId

    var toText by mutableStateOf("")
        protected set
    var amountText by ReviewInput("") { reviewActions.retirePlan() }
        protected set
    var check by ReviewInput<AddressCheck?>(null) { reviewActions.retirePlan() }
        protected set
    var isMax by ReviewInput(false) { reviewActions.retirePlan() }
        protected set
    var loadError by mutableStateOf<String?>(null)
        protected set

    override val readFailed: Boolean get() = loadError != null

    var phase by mutableStateOf<Phase?>(null)
        private set

    private var checkRunning by mutableStateOf(false)
    private var checkToken: Any? = null
    override open val checking: Boolean get() = checkRunning

    protected suspend fun <T> networkCheck(block: suspend () -> T): T {
        val token = Any()
        checkToken = token
        checkRunning = true
        try {
            return block()
        } finally {
            if (checkToken === token) {
                checkToken = null
                checkRunning = false
            }
        }
    }

    var sendError by mutableStateOf<String?>(null)
        private set

    var keyInvalidated by mutableStateOf(false)
        private set

    var sentTo by ReviewInput<Set<String>>(emptySet()) { reviewActions.retirePlan() }
        protected set

    final override val walletId: Long get() = entry.id
    final override val signed: Boolean get() = phase != null

    internal val maxDraft = DraftMax()

    private var checkJob: Job? = null

    protected fun launch(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(Dispatchers.Main.immediate, block = block)

    protected abstract fun validate(text: String): AddressCheck

    protected abstract fun afterCheck()

    protected open fun recipientEdited() {}

    fun setTo(text: String) {
        reviewActions.retirePlan()
        maxDraft.cancel()
        check = null
        recipientEdited()
        toText = text
        checkJob?.cancel()
        checkJob = launch {
            check = withContext(Dispatchers.Default) {
                delay(150)
                if (text.isBlank()) null else validate(text)
            }
            afterCheck()
        }
    }

    open fun paste(raw: String) = setTo(raw.trim())

    open fun selectAsset(a: AssetId) {}

    val recipient: String? get() = (check as? AddressCheck.Valid)?.normalized

    val recipientError: String? get() = RecipientText.of(chain, toText, check)

    protected abstract fun addressOf(e: WalletEntry): String?

    protected abstract fun ownAddresses(): Collection<String>

    abstract val ownAddress: String?

    private fun same(a: String, b: String): Boolean = LookAlike.same(a, b, chain)

    protected open fun isOwn(address: String): Boolean = ownAddress?.let { same(it, address) } == true

    val isOwnAddress: Boolean get() = recipient?.let(::isOwn) == true

    open fun walletAt(address: String): WalletEntry? = model.walletList.value.firstOrNull { e -> addressOf(e)?.let { same(it, address) } == true }

    val ownWallet: WalletEntry? get() = recipient?.let(::walletAt)

    val lookAlike: String? get() = recipient?.let { r -> LookAlike.match(r, sentTo + ownAddresses() + listOfNotNull(ownAddress), chain) }

    val parsed: Money.Parsed get() = Money.parse(amountText, asset)
    abstract val amount: BigInteger?
    abstract val balance: BigInteger
    abstract val overBalance: Boolean
    abstract val planError: String?
    abstract val canReview: Boolean

    abstract fun sendPlan(): P?

    internal val reviewActions: ReviewActions<P> = ReviewActions<P>({ phase is Phase.Signing }) { plan, warning ->
        model.chainSend === this && phase == null && sendPlan() == plan && warning == (lookAlike != null)
    }

    abstract fun reload()

    abstract fun amountLabel(units: BigInteger, asset: AssetId = this.asset): String

    protected abstract fun adapter(): SendAdapter<P>

    protected open fun onNothingSent(why: NothingSentReason) {}

    protected abstract fun refreshAfterSend()

    @Volatile private var padLine: SendText.Target? = null

    private fun pipeline(): SendPipeline<P> = model.sendPipeline(
        adapter(), entry.id, { padLine }, { keyInvalidated = true },
        session = SessionGuard { r ->
            when {
                model.chainSend !== this -> NothingSentReason.CLOSED
                model.wallet.value?.id != entry.id -> NothingSentReason.OTHER_WALLET
                sendPlan() != r -> NothingSentReason.CHANGED
                else -> null
            }
        },
        afterSign = { secret -> model.fillPool(entry.id, secret) },
    )

    fun send(reviewed: P? = sendPlan()) {
        if (phase != null) return
        val r = reviewed ?: return
        sendError = null
        phase = Phase.Signing
        launch {
            if (chain == ChainKind.TRON) model.sendOperation { performSend(r) } else performSend(r)
        }
    }

    private suspend fun performSend(r: P) {
        val pipeline = pipeline()
        var stored: SignOutcome.Stored<P>? = null
        try {
            padLine = SendText.target(r.amount, r.asset, r.to)
            when (val o = pipeline.sign(r, AppText(R.string.review_send_amount, amountLabel(r.amount, r.asset)))) {
                is SignOutcome.Stored -> stored = o
                is SignOutcome.NothingSent -> {
                    sendError = SendText.nothingSent(o.why, o.error)
                    onNothingSent(o.why)
                    return
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            sendError = SendText.failure(e)
            return
        } finally {
            if (stored == null && phase == Phase.Signing) phase = null
        }
        val st = checkNotNull(stored)
        suspend fun deliver() {
            model.lastAsset = r.asset
            phase = try {
                when (pipeline.broadcast(st)) {
                    is BroadcastResult.Accepted -> Phase.Sent(st.signed.id)
                    is BroadcastResult.Rejected -> Phase.Failed(AppText(R.string.outcome_rejected_nothing_sent))
                    BroadcastResult.NoAnswer -> Phase.Failed(SendText.STILL_SENDING)
                }
            } catch (e: CoreFailure) {
                Phase.Failed(SendText.failure(e))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                Phase.Failed(SendText.STILL_SENDING)
            }
            refreshAfterSend()
        }
        deliverStored(chain) { deliver() }
        st.cancelled?.let { throw it }
    }

    override fun close() {
        reviewActions.invalidate()
        maxDraft.cancel()
        checkJob?.cancel()
    }

    companion object {
        internal suspend fun deliverStored(chain: ChainKind, publish: suspend () -> Unit) {
            if (chain == ChainKind.TRON) withContext(kotlinx.coroutines.NonCancellable) { publish() } else publish()
        }

        const val LOAD_RETRY_MS = 15_000L

        internal fun start(model: AppModel, scope: CoroutineScope, e: WalletEntry, asset: AssetId): ChainSendFlow<*>? = if (e.watch) null else when (asset.chain) {
            ChainKind.BTC -> if (e.btcXpub == null) null else BtcSendFlow(model, scope, e).also { it.load() }
            ChainKind.TRON -> {
                val from = model.tronAddresses.value[e.id]
                val sync = model.tronSyncOrNull
                if (from == null || sync == null) null else TronSendFlow(model, scope, e, from, sync, asset).also { it.start() }
            }
            ChainKind.SOLANA -> model.solanaAddresses.value[e.id]?.let { SolanaSendFlow(model, scope, e, it, asset) }
            ChainKind.ETH, ChainKind.BNB -> null
        }
    }
}

internal fun <P : SendPlan> AppModel.sendPipeline(
    adapter: SendAdapter<P>,
    walletId: Long,
    padLine: () -> SendText.Target?,
    onInvalidated: () -> Unit,
    session: SessionGuard<P>,
    afterSign: (WalletSecret) -> Unit,
): SendPipeline<P> = SendPipeline(
    adapter = adapter,
    keys = object : SendKeys {
        override fun watchOnly() = gate.watchOnly(walletId)
        override fun check() {
            if (gate.needsPhrase(walletId)) throw VaultException.KeyInvalidated(null)
        }
        override fun open(unlocked: AutoCloseable) = gate.openSeed(unlocked as VaultKey, walletId)
        override fun invalidated() {
            onInvalidated()
            markKeyInvalidated()
        }
    },
    authorize = { title -> padLine().let { t -> gate.unlock(title, t?.let(SendText::padLine), PadKind.SEND, bar = AppText(R.string.send_title), send = t) } },
    session = session,
    network = coreNetwork,
    signer = signerDispatcher,
    afterSign = afterSign,
)
