package app.flickwallet.data.chain.tron

import app.flickwallet.data.protocol.TronProtocol
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import app.flickwallet.data.history.FirstResult
import app.flickwallet.data.history.HistoryFailure
import app.flickwallet.data.history.PagedHistory
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.net.NetFailure
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.sync.DispatchWindow

import app.flickwallet.data.sync.ReadOrder
import app.flickwallet.data.net.refusal
class TronHistorySource(private val sync: TronSync, private val clock: Clock) : PagedHistory {
    override val pauseMs get() = sync.providers.net.historyCaps.pauseMs

    override suspend fun streams(walletId: Long): List<String> = STREAMS
    override suspend fun account(walletId: Long) = sync.tronAddress(walletId)
    override suspend fun eligible(walletId: Long): List<String> = if (account(walletId) == null) emptyList() else STREAMS

    override suspend fun next(walletId: Long, stream: String, pace: suspend () -> Unit): FirstResult {
        val order = sync.authority(walletId)
        return try {
            order.requireActive()
            withContext(order) { read(walletId, stream, pace).also { order.requireActive() } }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (order.current()) throw e
            throw DispatchWindow.End()
        }
    }

    private suspend fun read(walletId: Long, stream: String, pace: suspend () -> Unit): FirstResult {
        val tron = sync.tronAddress(walletId) ?: return FirstResult.Failed(null, HistoryFailure.Unexpected)
        val repo = sync.repository(walletId, tron)
        val key = TronProtocol.pageKey(stream)
        val cursor = repo.meta(key)
        val request = checkNotNull(currentCoroutineContext()[ReadOrder])
            .history(walletId, repo, tron, key, cursor, DONE) ?: return FirstResult.Done
        if (!sync.providers.hasHistory) return FirstResult.Done
        return try {
            require(stream in STREAMS)
            pace()
            DispatchWindow.check()
            val page = sync.providers.page(tron, cursor, token = stream == STREAM_USDT)
            val asset = if (stream == STREAM_TRX) AssetId.TRX else AssetId.USDT_TRON
            val now = clock.nowMs()
            val delta = request.received(TronSync.Transfers.page(page, asset, tron, now), page.next)
            repo.applyPage(delta)
            if (delta.next == null) FirstResult.Done else FirstResult.More
        } catch (e: CancellationException) {
            throw e
        } catch (e: NetFailure) {
            FirstResult.Failed(
                (e as? NetFailure.RateLimited)?.retryAfterMs,
                when (e) {
                    is NetFailure.RateLimited -> HistoryFailure.RateLimited
                    is NetFailure.Timeout -> HistoryFailure.Timeout
                    is NetFailure.Unreachable -> HistoryFailure.Offline
                    is NetFailure.Server -> HistoryFailure.Server(e.status)
                    is NetFailure.Refused -> if (refusal(e.status)) HistoryFailure.Blocked else HistoryFailure.Server(e.status)
                    else -> HistoryFailure.Unexpected
                },
            )
        }
    }

    companion object {
        const val STREAM_TRX = TronProtocol.NATIVE_STREAM
        const val STREAM_USDT = TronProtocol.TOKEN_STREAM
        val STREAMS = listOf(STREAM_TRX, STREAM_USDT)

        const val META_PREFIX = TronProtocol.META_PREFIX
        const val DONE = TronProtocol.DONE
    }
}
