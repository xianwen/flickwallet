package app.flickwallet.model

import java.math.BigInteger
import app.flickwallet.core.ChainKind
import app.flickwallet.data.format.AmountUsd
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.linesBeforeKey
import app.flickwallet.data.store.BalanceRow
import app.flickwallet.data.store.Direction
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import app.flickwallet.data.store.TxRow

import app.flickwallet.data.sync.ChainReadState
data class ChainInputs(
    val chain: ChainKind,
    val address: String? = null,
    val balances: Map<AssetId, BalanceRow> = emptyMap(),
    val activity: List<TxRow> = emptyList(),
    val hidden: List<TxRow> = emptyList(),
    val receiving: Map<AssetId, BigInteger> = emptyMap(),
    val notSpam: Set<Long> = emptySet(),
) {
    val savedReadAtMs: Long? get() = balances.values.maxOfOrNull { it.readAt }

    val lines: Boolean get() = address != null || chain.linesBeforeKey

    fun unread(assets: List<AssetId>): Set<AssetId> =
        if (address == null) emptySet() else assets.filter { it.chain == chain && it !in balances }.toSet()

    fun row(id: Long): TxRow? = activity.firstOrNull { it.id == id } ?: hidden.firstOrNull { it.id == id }

    fun rowUi(t: TxRow, btcTip: Long?, now: Long, nameOf: (String) -> String?, usd: AmountUsd.Inputs): RowUi = when (chain) {
        ChainKind.BTC -> RowUi.ofBtc(t, btcTip, now, nameOf, usd)
        ChainKind.SOLANA, ChainKind.TRON -> RowUi.ofTron(t, now, nameOf, usd)
        ChainKind.ETH, ChainKind.BNB -> error("Ethereum's rows are built from the wallet's own repository")
    }

    companion object {
        fun none(chain: ChainKind) = ChainInputs(chain)
    }
}

internal val TxRow.listed: Boolean
    get() = !(direction == Direction.IN && amount.signum() == 0)

internal fun chainInputsOf(id: Long, btcw: BtcWiring, tronw: TronWiring, solw: SolanaWiring): kotlinx.coroutines.flow.Flow<List<ChainInputs>> =
    kotlinx.coroutines.flow.combine(listOf(btcw.btcInputsOf(id), tronw.inputsOf(id), solw.inputsOf(id))) { it.toList() }

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun readsWhenMade(
    made: kotlinx.coroutines.flow.StateFlow<Boolean>,
    scope: kotlinx.coroutines.CoroutineScope,
    reads: () -> kotlinx.coroutines.flow.StateFlow<Map<Long, ChainReadState>>,
): kotlinx.coroutines.flow.StateFlow<Map<Long, ChainReadState>> =
    made.flatMapLatest { if (it) reads() else kotlinx.coroutines.flow.flowOf(emptyMap()) }
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptyMap())
