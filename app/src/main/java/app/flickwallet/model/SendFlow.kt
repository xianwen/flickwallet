package app.flickwallet.model

import app.flickwallet.R
import app.flickwallet.ui.ButtonAction
import android.app.Activity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.flickwallet.core.AddressCheck
import app.flickwallet.core.CoreFailure
import app.flickwallet.core.FlickCore
import app.flickwallet.core.Network
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.rpc.BroadcastResult
import app.flickwallet.data.send.FeeMath
import app.flickwallet.data.send.FeeOption
import app.flickwallet.data.send.LookAlike
import app.flickwallet.data.send.QuoteResult
import app.flickwallet.data.send.SendQuote
import app.flickwallet.data.send.SpeedUpQuote
import app.flickwallet.data.send.EthSendAdapter
import app.flickwallet.data.send.EthSendPlan
import app.flickwallet.data.send.NothingSentReason
import app.flickwallet.data.send.SendPipeline
import app.flickwallet.data.send.SignOutcome
import app.flickwallet.data.send.Speed
import app.flickwallet.data.store.Counterparty
import app.flickwallet.data.store.PriceRow
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletRules
import kotlin.coroutines.cancellation.CancellationException

import app.flickwallet.core.ChainKind
import app.flickwallet.data.live.DropRules
import app.flickwallet.data.price.PricePair
import app.flickwallet.data.price.UsdPrices
import app.flickwallet.data.store.NonceHeldException
val signerDispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "flick-signer") }.asCoroutineDispatcher()

data class Reviewed(
    val to: String,
    val amount: BigInteger,
    val asset: AssetId,
    val network: Network,
    val from: WalletInfo,
    val quote: SendQuote,
    val option: FeeOption,
) {
    private fun key(): List<Any?> = listOf(to, amount, asset, network, from, quote.copy(replaces = null), quote.replaces?.hash, option)

    override fun equals(other: Any?): Boolean = other is Reviewed && key() == other.key()

    override fun hashCode(): Int = key().hashCode()
}

class SendFlow(private val model: AppModel, private val scope: CoroutineScope, initial: AssetId?) : OpenSend {
    internal val appModel: AppModel get() = model
    private val account = model.wallet.value!!.also { require(!it.watch) { "watch-only wallet" } }

    private val initialAsset = initial ?: model.lastAsset?.takeIf { it.chain == ChainKind.ETH } ?: AssetId.ETH
    override val chain = initialAsset.chain
    val native = if (chain == ChainKind.BNB) AssetId.BNB else AssetId.ETH
    private val pricePair = if (chain == ChainKind.BNB) PricePair.BNB_USD else PricePair.ETH_USD
    init { require(chain == ChainKind.ETH || chain == ChainKind.BNB && model.coreNetwork == Network.MAINNET) }
    override val walletId: Long get() = account.id
    override val signed: Boolean get() = phase != null

    private val repo = model.repoFor(account.id, account.address)
    private val service = if (chain == ChainKind.BNB) model.bnb.wallet(account.id, checkNotNull(account.address) { "a watch-only wallet never sends" }).sends() else model.sendService(account)

    val from: WalletInfo get() = account

    private fun launch(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(Dispatchers.Main.immediate, block = block)

    val fromWallet: WalletInfo? = account

    val assets: List<AssetId> = if (chain == ChainKind.BNB) AssetId.entries.filter { it.chain == chain } else listOf(AssetId.ETH) + model.net.tokens

    val networkName: String = DetailRows.network(chain, model.coreNetwork)

    val manyWallets: Boolean get() = model.walletList.value.size >= 2

    fun fromName(names: AccountNames.Names): String = names.of(account.id) ?: account.name

    val sentStep: String = if (chain == ChainKind.ETH && model.coreNetwork == Network.MAINNET) AppText(R.string.step_sent_eth) else AppText(R.string.step_sent_on, networkName)

    val sendingStep: String = if (chain == ChainKind.ETH && model.coreNetwork == Network.MAINNET) AppText(R.string.step_sending_eth) else AppText(R.string.step_sending_on, networkName)
    var asset by ReviewInput(initialAsset) { reviewActions.retirePlan() }
        private set
    var toText by mutableStateOf("")
        private set
    var amountText by ReviewInput("") { reviewActions.retirePlan() }
        private set
    var check by ReviewInput<AddressCheck?>(null) { reviewActions.retirePlan() }
        private set
    var quote by ReviewInput<QuoteResult?>(null) { reviewActions.retirePlan() }
        private set

    override val readFailed: Boolean get() = quote is QuoteResult.Unavailable
    var quoting by mutableStateOf(false)
        private set
    private var quoteToken: Any? = null

    override val checking: Boolean get() = quoting
    var speed by ReviewInput(Speed.NORMAL) { reviewActions.retirePlan() }
    var speedMovedFrom by mutableStateOf<Speed?>(null)
    internal val reviewActions: ReviewActions<Reviewed> = ReviewActions<Reviewed>({ phase == Phase.SIGNING }) { plan, warning ->
        model.send === this && phase == null && reviewed == plan && speedUpMatches &&
            (isSpeedUp || (warning == (lookAlike != null) && !overBalance && !noEthForFee))
    }
    val armed: Boolean get() = reviewActions.armedFor(reviewed)

    var balances by ReviewInput<Map<AssetId, BigInteger>>(emptyMap()) { reviewActions.retirePlan() }
        private set
    var activity by ReviewInput<List<TxRow>>(emptyList()) { reviewActions.retirePlan() }
        private set
    var price by mutableStateOf<PriceRow?>(null)
        private set

    var stable by mutableStateOf(model.savedPrices.value?.prices?.stableOnly())
        private set

    var counterparties by ReviewInput<List<Counterparty>>(emptyList()) { reviewActions.retirePlan() }
        private set
    var loaded by mutableStateOf(false)
        private set

    private var quoteJob: Job? = null
    private var quotedFor: Pair<String, AssetId>? = null
    var quotedAtMs = 0L
        private set
    internal val maxDraft = DraftMax()

    var speedUpOf by mutableStateOf<TxRow?>(null)
        private set

    var speedUpResult by mutableStateOf<SpeedUpQuote?>(null)
        private set

    private var fixedAmount: BigInteger? = null

    private lateinit var reviewQuote: suspend () -> SpeedUpQuote

    internal fun startSpeedUp(row: TxRow, quoteForReview: suspend () -> SpeedUpQuote) {
        reviewQuote = quoteForReview
        speedUpOf = row
        asset = row.asset
        fixedAmount = row.amount
        amountText = Money.exact(row.amount, row.asset)
        setTo(row.counterparty ?: "")
    }

    val isSpeedUp: Boolean get() = speedUpOf != null

    private val speedUpOption: FeeOption? get() = okQuote?.options?.lastOrNull()

    fun oldFee(): BigInteger? {
        val old = speedUpOf ?: return null
        val q = okQuote
        val gas = old.gasLimit ?: return null
        val maxFee = old.maxFee ?: return null
        val tip = old.maxPriority ?: return null
        val base = q?.baseFee ?: return gas.toBigInteger() * maxFee
        return gas.toBigInteger() * (base + tip).min(maxFee)
    }

    val speedUpMatches: Boolean get() = speedUpOf?.hash?.let { okQuote?.replaces?.hash == it } ?: true

    val nothingToSpeedUp: Boolean
        get() = isSpeedUp && phase == Phase.REJECTED && rejectMessage?.let { DropRules.isNonceTooLow(it) } == true

    fun load() {
        watchPrice()
        launch {
            if (chain == ChainKind.ETH) model.resolveSendersSoon()
            balances = repo.balances().mapValues { it.value.units }
            activity = repo.activity().filter { it.asset.chain == chain }
            counterparties = model.allCounterparties(chain)
            loaded = true
        }
    }

    private var priceWatch: Job? = null
    private var stableWatch: Job? = null

    private fun watchPrice() {
        priceWatch?.cancel()
        priceWatch = launch {
            model.prices.observe(pricePair).collect { row ->
                price = row
                if (model.send !== this@SendFlow) priceWatch?.cancel()
            }
        }
        stableWatch?.cancel()
        stableWatch = launch {
            model.prices.observeRows().collect { rows ->
                stable = UsdPrices.of(rows, System.currentTimeMillis()).stableOnly()
                if (model.send !== this@SendFlow) stableWatch?.cancel()
            }
        }
    }

    fun selectAsset(a: AssetId) {
        require(a in assets)
        if (a == asset) return
        asset = a
        maxDraft.cancel()
        model.lastAsset = a
        amountText = ""
        requote()
    }

    fun setTo(text: String) {
        if (text == toText) return
        maxDraft.cancel()
        toText = text
        trimmedOnPaste = false
        check = null
        reviewActions.invalidate()
        requote()
        launch {
            val c = if (text.isBlank()) null else withContext(Dispatchers.Default) { FlickCore.validateAddress(model.coreNetwork, text) }
            if (toText == text) {
                check = c
                requote()
            }
        }
    }

    var trimmedOnPaste by mutableStateOf(false)
        private set

    fun paste(raw: String) {
        val t = raw.trim()
        setTo(t)
        trimmedOnPaste = t != raw
    }

    val recipientError: String? get() = RecipientText.of(chain, toText, check)

    fun setAmount(text: String) {
        amountText = text
        maxDraft.cancel()
        requote()
    }

    val recipient: String? get() = (check as? AddressCheck.Valid)?.normalized

    val recipientIsTokenContract: AssetId?
        get() = recipient?.let { r -> assets.firstOrNull { it != native && service.net.tokenContract(it).equals(r, ignoreCase = true) } }

    val ownWallet: WalletEntry? get() = ownWalletAt(recipient)

    fun ownWalletAt(address: String?): WalletEntry? = WalletRules.ownWalletAt(address, model.walletList.value)

    val isOwnAddress: Boolean get() = recipient.equals(account.address, ignoreCase = true)

    val spendable: BigInteger get() = FeeMath.spendableForSend(asset, balances[asset] ?: BigInteger.ZERO, activity)

    val ethSpendable: BigInteger get() = FeeMath.spendableForSend(native, balances[native] ?: BigInteger.ZERO, activity)

    val parsed: Money.Parsed get() = Money.parse(amountText, asset)

    val amount: BigInteger? get() = fixedAmount ?: (parsed as? Money.Parsed.Ok)?.units?.takeIf { it.signum() > 0 }

    val okQuote: SendQuote? get() = (quote as? QuoteResult.Ok)?.quote?.takeIf { recipient != null && quotedFor == (recipient!! to asset) }

    val option: FeeOption? get() = if (isSpeedUp) speedUpOption else okQuote?.options?.let { o -> o.firstOrNull { it.speed == speed } ?: o.last() }

    val overBalance: Boolean get() = amount?.let { it > spendable } ?: false

    val noEthForFee: Boolean get() = option?.let { ethSpendable < it.maxCost + (if (asset == native) amount ?: BigInteger.ZERO else BigInteger.ZERO) } ?: false

    val showsNoEthForFee: Boolean get() = noEthForFee && !(overBalance && asset == native)

    val lookAlike: String?
        get() = recipient?.let { r ->
            LookAlike.match(r, LookAlike.trusted(counterparties, model.walletList.value.mapNotNull { it.address } + listOfNotNull(account.address)), chain)
        }

    fun ownWalletName(address: String, names: AccountNames.Names): String? = model.walletList.value.firstOrNull { it.address.equals(address, ignoreCase = true) }?.let(names::of)

    fun known(address: String): Counterparty? = counterparties.firstOrNull { it.address.equals(address, ignoreCase = true) }

    val firstTime: Boolean
        get() = loaded && recipient?.let { r -> ownWallet == null && known(r)?.sentTo != true } == true

    val canReview: Boolean
        get() = loaded && recipient != null && recipientIsTokenContract == null && amount != null && !overBalance && okQuote != null && !noEthForFee

    internal val maxAction: ButtonAction
        get() {
            if (asset == native) {
                val picked = model.sendPicker?.takeIf { it.toText == toText && toText == toText.trim() }
                val valid = (picked?.addr as? AddressClass.Valid)?.takeIf { it.kind == AddressKind.ETHEREUM }
                val to = recipient ?: valid?.normalized?.takeIf { check == null }
                    ?: return ButtonAction.Disabled(recipientError ?: AppText(AddressKind.of(chain).needs, asset.symbol))
                val token = assets.firstOrNull { it != native && service.net.tokenContract(it).equals(to, ignoreCase = true) }
                if (token != null) return ButtonAction.Disabled(AppText(R.string.send_token_contract, token.symbol))
                if (quote is QuoteResult.FeeOverLimit) return ButtonAction.Disabled(SendText.FEE_OVER_LIMIT)
                if (quote is QuoteResult.WouldFail) return ButtonAction.Disabled(AppText(R.string.send_would_fail))
            }
            val request = maxDraft.request
            return request.action(spendable.signum() > 0) { applyMax(request) }
        }

    fun max() = maxAction.click()

    private fun applyMax(request: DraftMax.Request) {
        if (!request.current || !request.requested) return
        val units = if (asset == native) {
            val fast = okQuote?.options?.last() ?: return
            FeeMath.ethMax(ethSpendable, fast)
        } else spendable
        request.complete {
            amountText = Money.input(units, asset)
            requote()
        }
    }

    fun waitingText(): String? {
        val until = (quote as? QuoteResult.Unavailable)?.rateLimitedUntilMs ?: return null
        val wall = System.currentTimeMillis() + (until - System.nanoTime() / 1_000_000)
        return AppText(R.string.history_next_try, HomeFormat.time(wall, System.currentTimeMillis(), words = AppFormatWords.current))
    }

    private fun retryAfterLimit() {
        val until = (quote as? QuoteResult.Unavailable)?.rateLimitedUntilMs ?: return
        launch {
            kotlinx.coroutines.delay((until - System.nanoTime() / 1_000_000).coerceAtLeast(500))
            if (quote is QuoteResult.Unavailable) requote()
        }
    }

    fun prefill(to: String?, amount: String?) {
        if (to != null) setTo(to)
        if (amount != null) setAmount(amount)
    }

    val priceAnswer: BigInteger? get() = HomeFormat.usableAnswer(price, System.currentTimeMillis())

    fun usd(units: BigInteger, a: AssetId): BigDecimal? = if (!model.net.showUsd) null else
        UsdPrices.forSend(stable, a, pricePair, priceAnswer)?.let { Money.usdValue(units, a, it) }

    fun feeUsd(o: FeeOption): BigDecimal? = usd(o.expectedCost, native)

    fun feeLine(o: FeeOption): String {
        val usd = feeUsd(o)
        val from = if (usd == null || !model.net.showUsd) null else HomeFormat.priceFrom(price, System.currentTimeMillis(), words = AppFormatWords.current)
        return SendText.feeLine(o.expectedCost, asset, usd, from)
    }

    fun requote() {
        quoteJob?.cancel()
        quoteToken = null
        quoting = false
        val to = recipient ?: run {
            quote = null
            return
        }
        if (recipientIsTokenContract != null) return
        val amt = amount ?: BigInteger.ONE
        val forAsset = asset
        val draft = maxDraft.request
        val speeding = speedUpOf
        val token = Any()
        quoteToken = token
        quoteJob = launch {
            quoting = true
            try { quoteOnce(to, amt, forAsset, draft, speeding) } finally {
                if (quoteToken === token) {
                    quoteToken = null
                    quoting = false
                }
            }
        }
    }

    private suspend fun quoteOnce(to: String, amt: BigInteger, forAsset: AssetId, draft: DraftMax.Request, speeding: TxRow?) {
        run {
            if (speeding != null) {
                val r = try {
                    reviewQuote()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    SpeedUpQuote.Unavailable(null)
                }
                speedUpResult = r
                quote = when (r) {
                    is SpeedUpQuote.Ok -> QuoteResult.Ok(r.quote)
                    is SpeedUpQuote.Unavailable -> QuoteResult.Unavailable(r.rateLimitedUntilMs)
                    else -> null
                }
                quotedFor = to to forAsset
                quotedAtMs = System.currentTimeMillis()
                retryAfterLimit()
                retryUnavailable(quote)
                return@run
            }
            val r = try {
                withContext(Dispatchers.IO) { service.quote(checkNotNull(account.address), forAsset, to, if (amt > spendable && spendable.signum() > 0) spendable else amt) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                QuoteResult.Unavailable(null)
            }
            if (!draft.current) return@run
            quote = r
            quotedFor = to to forAsset
            quotedAtMs = System.currentTimeMillis()
            if (okQuote != null) applyMax(draft)
            else if (r is QuoteResult.FeeOverLimit || r is QuoteResult.WouldFail) maxDraft.cancel()
            retryAfterLimit()
            retryUnavailable(r)
        }
    }

    private fun retryUnavailable(r: QuoteResult?) {
        if (r !is QuoteResult.Unavailable || r.rateLimitedUntilMs != null) return
        launch {
            kotlinx.coroutines.delay(ChainSendFlow.LOAD_RETRY_MS)
            if (quote === r && phase == null) requote()
        }
    }

    enum class Phase { SIGNING, SENDING, SENT, REJECTED, NO_ANSWER, CANCELLED, UNSENT }

    var phase by mutableStateOf<Phase?>(null)
        private set
    var hash by mutableStateOf<String?>(null)
        private set
    var rejectMessage by mutableStateOf<String?>(null)
        private set
    var signedAtMs by mutableLongStateOf(0L)
        private set
    var sentAtMs by mutableLongStateOf(0L)
        private set
    var keyInvalidated by mutableStateOf(false)
        private set
    var sendError by mutableStateOf<String?>(null)
        private set

    val reviewed: Reviewed?
        get() {
            val to = recipient ?: return null
            val amt = amount ?: return null
            val q = okQuote ?: return null
            val o = option ?: return null
            return Reviewed(to, amt, asset, model.coreNetwork, account, q, o)
        }

    var sent by mutableStateOf<Reviewed?>(null)
        private set

    private fun changedSince(r: Reviewed): Boolean {
        sendError = when {
            model.send !== this -> SendText.CLOSED
            model.wallet.value != r.from -> SendText.OTHER_WALLET
            reviewed != r -> SendText.CHANGED
            speedUpOf != null && r.quote.replaces?.hash != speedUpOf?.hash -> SendText.CHANGED
            speedUpOf?.let { o -> !r.to.equals(o.counterparty, ignoreCase = true) || r.amount != o.amount || r.asset != o.asset } == true ->
                SendText.CHANGED
            else -> return false
        }
        return true
    }

    fun launchSend(activity: Activity, r: Reviewed, onSigned: () -> Unit) {
        launch {
            val ok = try {
                send(activity, r)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sendError = SendText.failure(e)
                false
            }
            if (ok && model.send === this@SendFlow) onSigned()
        }
    }

    private fun planOf(r: Reviewed): EthSendPlan =
        EthSendPlan.of(service.net, account.id, r.from.index, checkNotNull(account.address), r.to, r.asset, r.amount, r.network, r.quote, r.option)

    private fun pipeline(r: Reviewed): SendPipeline<EthSendPlan> = model.sendPipeline(
        EthSendAdapter(service), account.id, { SendText.target(r.amount, r.asset, r.to) }, { keyInvalidated = true },
        session = { if (changedSince(r)) NothingSentReason.CHANGED else null },
        afterSign = { secret -> model.noteGroupAddress(account, secret); model.fillPool(account.id, secret) },
    )

    suspend fun send(activity: Activity, r: Reviewed): Boolean {
        if (phase != null) return false
        if (r.network != model.coreNetwork) {
            sendError = SendText.OTHER_NETWORK
            return false
        }
        if (changedSince(r)) return false
        sendError = null
        phase = Phase.SIGNING
        val pipeline = pipeline(r)
        var stored: SignOutcome.Stored<EthSendPlan>? = null
        try {
            when (val o = pipeline.sign(planOf(r), SendText.promptTitle(r.amount, r.asset, r.to))) {
                is SignOutcome.Stored -> stored = o
                is SignOutcome.NothingSent -> {
                    when (o.why) {
                        NothingSentReason.OTHER_NETWORK -> sendError = SendText.OTHER_NETWORK
                        NothingSentReason.FAILED -> o.error?.let { e ->
                            sendError = SendText.failure(e)
                            if (e is NonceHeldException) requote()
                        }
                        else -> {}
                    }
                    return false
                }
            }
        } finally {
            if (stored == null && phase == Phase.SIGNING) phase = null
        }
        val st = checkNotNull(stored)
        val s = st.signed
        sent = r
        hash = s.id
        signedAtMs = System.currentTimeMillis()
        phase = Phase.SENDING
        launch {
            val r = try {
                pipeline.broadcast(st)
            } catch (e: CoreFailure) {
                rejectMessage = SendText.failure(e).also { localRefusal = it }
                phase = Phase.REJECTED
                return@launch
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                phase = Phase.NO_ANSWER
                return@launch
            }
            sentAtMs = System.currentTimeMillis()
            phase = when (r) {
                is BroadcastResult.Accepted -> Phase.SENT
                is BroadcastResult.Rejected -> {
                    rejectMessage = r.message
                    Phase.REJECTED
                }
                BroadcastResult.NoAnswer -> Phase.NO_ANSWER
            }
        }
        st.cancelled?.let { throw it }
        return true
    }

    fun sendNow() {
        val h = hash ?: return
        launch {
            phase = Phase.SENDING
            val row = repo.activity().firstOrNull { it.hash == h && it.logIndex == -1L }
            if (row == null) {
                phase = Phase.NO_ANSWER
                return@launch
            }
            sendError = null
            try {
                withContext(Dispatchers.IO) { service.rebroadcast(row, System.currentTimeMillis()) }
            } catch (e: CoreFailure) {
                sendError = SendText.failure(e)
                phase = Phase.NO_ANSWER
                return@launch
            }
            val now = repo.activity().firstOrNull { it.hash == h && it.logIndex == -1L }
            phase = phaseFor(now) ?: Phase.NO_ANSWER
            if (phase == Phase.SENT && sentAtMs == 0L) sentAtMs = System.currentTimeMillis()
        }
    }

    fun followRow(row: TxRow?) {
        if (phase == null || phase == Phase.SIGNING || phase == Phase.SENDING || phase == Phase.CANCELLED) return
        val p = phaseFor(row) ?: return
        if (p == Phase.REJECTED) rejectMessage = row?.error ?: rejectMessage
        if (p == Phase.SENT && sentAtMs == 0L) sentAtMs = row?.updatedAt ?: System.currentTimeMillis()
        phase = p
    }

    private fun phaseFor(row: TxRow?): Phase? = when (row?.status) {
        TxStatus.PENDING, TxStatus.CONFIRMED, TxStatus.FINAL -> Phase.SENT
        TxStatus.UNSEEN -> Phase.NO_ANSWER
        TxStatus.REJECTED -> Phase.REJECTED
        TxStatus.DROPPED, TxStatus.REPLACED -> Phase.UNSENT
        else -> null
    }

    suspend fun keepFresh() {
        var limit = 15_000L
        while (true) {
            if (phase == null && !quoting && System.currentTimeMillis() - quotedAtMs > limit) requote()
            limit = 30_000L
            kotlinx.coroutines.delay(5_000)
        }
    }

    fun backToReview() {
        phase = null
        hash = null
        sent = null
        rejectMessage = null
        localRefusal = null
        sendError = null
        reviewActions.invalidate()
        requote()
    }

    override fun close() {
        maxDraft.cancel()
        reviewActions.invalidate()
        priceWatch?.cancel()
        stableWatch?.cancel()
        if (model.send === this) model.send = null
    }

    fun rejectReason(): String = if (stoppedHere) SendWords.of(rejectMessage)!! else SendWords.rejectReason(rejectMessage)

    val stoppedHere: Boolean get() = rejectMessage.let { it != null && (it == localRefusal || it.startsWith("Nothing was sent.")) }

    private var localRefusal: String? = null
}
