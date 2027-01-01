package app.flickwallet.model

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.flickwallet.core.ChainKind
import app.flickwallet.core.CoreFailure
import app.flickwallet.data.send.SpeedUpQuote
import app.flickwallet.data.store.TxRow
import app.flickwallet.nav.Route

import app.flickwallet.data.model.AssetId
internal class SendSessions(
    private val model: AppModel,
    private val scope: CoroutineScope,
    private val accounts: AccountSession,
    private val liveSync: LiveSync,
) {

    @Volatile var lastAsset: AssetId? = null

    var chainSend: OpenSend? = null
        set(value) {
            pendingTronEntry = null
            val old = field
            field = value
            if (old !== value) {
                pendingCheck = null
                old?.close()
            }
        }

    var send: SendFlow?
        get() = chainSend as? SendFlow
        set(value) {
            if (value != null || chainSend is SendFlow) chainSend = value
        }

    fun backfillFee(hash: String) {
        val id = accounts._wallet.value?.id ?: return
        val e = liveSync.engineOrNull ?: return
        scope.launch(Dispatchers.IO) { runCatching { e.backfillFees(id, setOf(hash)) } }
    }

    fun resolveSendersSoon() {
        val id = accounts._wallet.value?.id ?: return
        val e = liveSync.engineOrNull ?: return
        scope.launch(Dispatchers.IO) { runCatching { e.backfillSenders(id) } }
    }

    suspend fun sendNow(row: TxRow): String? = withContext(Dispatchers.IO) {
        try {
            val account = checkNotNull(accounts._wallet.value)
            val address = checkNotNull(account.address)
            val service = if (row.asset.chain == ChainKind.BNB) model.bnb.wallet(account.id, address).sends()
                else liveSync.sync.sendService(accounts.repo, address)
            service.rebroadcast(row, System.currentTimeMillis())
            null
        } catch (e: CoreFailure) {
            SendText.failure(e)
        } catch (_: Exception) {
            null
        }
    }

    val checking = androidx.compose.runtime.mutableStateMapOf<String, Long>()

    private var pendingCheck: Review? = null

    private inner class Review(val wallet: WalletInfo, val row: TxRow) {
        private val service = if (row.asset.chain == ChainKind.BNB) model.bnb.wallet(wallet.id, checkNotNull(wallet.address) { "a watch-only wallet never sends" }).sends() else model.sendService(wallet)

        suspend fun quote(): SpeedUpQuote {
            val answer = withContext(Dispatchers.IO) { service.speedUpQuote(row) }
            if (answer is SpeedUpQuote.Done) {
                checking[row.hash] = model.sendCheckTime()
                if (pendingCheck === this) {
                    pendingCheck = null
                    if (row.asset.chain == ChainKind.BNB) model.bnb.wallet(wallet.id, checkNotNull(wallet.address)).refreshPending() else liveSync.checkSend(wallet)
                }
            }
            return answer
        }
    }

    fun startSpeedUp(row: TxRow): SendFlow {
        chainSend = null
        return SendFlow(model, scope, row.asset).also {
            send = it
            it.load()
            val review = Review(it.from, row)
            pendingCheck = review
            it.startSpeedUp(row, review::quote)
        }
    }

    fun startSend(asset: AssetId?): SendFlow =
        SendFlow(model, scope, asset).also {
            send = it
            it.load()
        }

    var picker: SendPicker? = null
        set(value) {
            field?.recipientChanged = null
            field = value
            value?.recipientChanged = { text ->
                val flow = chainSend
                if (flow != null && !flow.signed && flow.walletId == value.walletId) {
                    when (flow) {
                        is SendFlow -> if (!flow.isSpeedUp) flow.setTo(text)
                        is ChainSendFlow<*> -> flow.setTo(text)
                    }
                }
            }
        }

    private var pendingTronEntry: Any? = null
    private val activeId: Long? get() = accounts._wallet.value?.id

    fun pickerFor(route: Route.Send): SendPicker {
        val (asset, to, amount, fixed) = route
        val fixedAsset = asset?.takeIf { fixed }
        val signed = chainSend?.signed == true
        picker?.takeIf {
            !signed && it.walletId == activeId && it.fixed == fixedAsset && it.scope == route.token && it.chain == route.chain && to == null && amount == null &&
                (hasFlowFor(it.asset) || pendingTronEntry === route.entry)
        }?.let { return it }
        if (!signed) chainSend = null
        pendingTronEntry = route.entry.takeIf { asset?.chain == ChainKind.TRON && to != null }
        return SendPicker(model.coreNetwork, fixedAsset, asset, to, activeId, route.token, route.chain).also { picker = it }
    }

    private fun hasFlowFor(asset: AssetId?): Boolean = asset == null || chainSend?.chain == asset.chain

    fun ethSendFor(asset: AssetId): SendFlow {
        send?.takeIf { it.chain == asset.chain && !it.isSpeedUp && it.phase == null && it.from == accounts._wallet.value }?.let { it.selectAsset(asset); return it }
        chainSend = null
        return startSend(asset)
    }

    fun chainSendFor(asset: AssetId): ChainSendFlow<*>? {
        (chainSend as? ChainSendFlow<*>)?.takeIf { it.chain == asset.chain && !it.signed && it.walletId == activeId }?.let { it.selectAsset(asset); return it }
        val e = accounts._walletList.value.firstOrNull { it.id == activeId } ?: return null
        return ChainSendFlow.start(model, scope, e, asset)?.also { chainSend = it }
    }

    val chainFlow: ChainSendFlow<*>? get() = chainSend as? ChainSendFlow<*>

    fun endSend() {
        picker = null
        chainSend = null
    }
}
