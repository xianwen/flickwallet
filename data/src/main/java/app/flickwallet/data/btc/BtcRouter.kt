package app.flickwallet.data.btc

import kotlinx.coroutines.CancellationException

enum class OwnServerFallback {
    NEVER,

    PUBLIC_ON_FAILURE,
}

class BtcRouter(private val public: BtcIndexer) : BtcIndexer {
    private class Own(val indexer: BtcIndexer, val fallback: OwnServerFallback)

    @Volatile private var own: Own? = null

    fun use(indexer: BtcIndexer?, fallback: OwnServerFallback = OwnServerFallback.NEVER) {
        own = indexer?.let { Own(it, fallback) }
    }

    val ownIndexer: BtcIndexer? get() = own?.indexer

    val fallback: OwnServerFallback? get() = own?.fallback

    val publicIndexer: BtcIndexer get() = public

    override val host: String get() = own?.indexer?.host ?: public.host

    override val members: List<BtcIndexer>
        get() = when (val o = own) {
            null -> public.members
            else -> if (o.fallback == OwnServerFallback.NEVER) listOf(o.indexer) else listOf(o.indexer) + public.members
        }

    override fun health(host: String) = own?.indexer?.takeIf { it.host == host }?.health(host) ?: public.health(host)


    private suspend fun <T> route(block: suspend (BtcIndexer) -> T): T {
        val o = own ?: return block(public)
        return try {
            block(o.indexer)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (o.fallback == OwnServerFallback.PUBLIC_ON_FAILURE && fallsBack(e)) block(public) else throw e
        }
    }

    override suspend fun tipHeight(): Long = route { it.tipHeight() }
    override suspend fun txCount(address: String): Int = route { it.txCount(address) }
    override val hasCounts: Boolean get() = own?.indexer?.hasCounts ?: public.hasCounts
    override suspend fun counts(address: String): BtcAddressCounts? = route { it.counts(address) }
    override suspend fun scanStats(address: String): BtcAddressStats = route { it.scanStats(address) }
    override suspend fun txs(address: String, maxConfirmed: Int): List<BtcTx> = route { it.txs(address, maxConfirmed) }
    override suspend fun history(address: String, maxConfirmed: Int): BtcHistory = route { it.history(address, maxConfirmed) }
    override suspend fun utxos(address: String): List<BtcIndexedUtxo> = route { it.utxos(address) }
    override suspend fun feeEstimates(): Map<Int, Double> = route { it.feeEstimates() }

    override suspend fun broadcast(rawHex: String): String = route { it.broadcast(rawHex) }

    override fun busyForMs(): Long = own.let { o -> if (o?.fallback == OwnServerFallback.NEVER) o.indexer.busyForMs() else public.busyForMs() }

    override fun reject(host: String) {
        val o = own
        if (o != null && o.indexer.host == host) o.indexer.reject(host) else public.reject(host)
    }

    override fun onNetworkBack() {
        own?.indexer?.onNetworkBack()
        public.onNetworkBack()
    }

    internal companion object {
        fun fallsBack(e: Throwable) = e is BtcIndexerException && !e.rejected && (e.unreachable || e.serverError)
    }
}

class RefusingIndexer(override val host: String = HOST) : BtcIndexer {
    private fun refuse(): Nothing = throw BtcIndexerException(MESSAGE, serverError = true, host = host)

    override suspend fun tipHeight(): Long = refuse()
    override suspend fun txCount(address: String): Int = refuse()
    override suspend fun txs(address: String, maxConfirmed: Int): List<BtcTx> = refuse()
    override suspend fun utxos(address: String): List<BtcIndexedUtxo> = refuse()
    override suspend fun feeEstimates(): Map<Int, Double> = refuse()
    override suspend fun broadcast(rawHex: String): String = refuse()

    companion object {
        const val HOST = "own-server-unreadable"
        const val MESSAGE = "Your server's saved settings cannot be read"
    }
}
