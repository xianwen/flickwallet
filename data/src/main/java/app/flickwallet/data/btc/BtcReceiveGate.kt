package app.flickwallet.data.btc

import app.flickwallet.data.store.Wallets
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

class BtcReceiveGate(private val wallets: Wallets) {
    private val done = CompletableDeferred<Unit>()

    fun filled() { done.complete(Unit) }

    fun receive(): Flow<Map<Long, String>> = flow { done.await(); emitAll(wallets.btcReceive()) }
    fun owners(): Flow<Map<String, Long>> = flow { done.await(); emitAll(wallets.observeBtcOwners()) }
}
