package app.flickwallet.model

import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.store.Store

internal class SessionDrain(
    parent: Job,
    launch: Store.Launch,
    clock: Clock,
    stop: () -> Unit,
    awaitIdle: suspend () -> Unit,
    io: CoroutineScope = CoroutineScope(Dispatchers.IO),
    boundMs: Long = 2_000,
) {
    private val session = launch.store.session(launch, parent, clock, stop, awaitIdle, io, boundMs)
    val reported get() = session.reported
    val closed get() = session.closed
    suspend fun <T> operation(name: String, block: suspend () -> T) = session.operation(name, block)

    fun close() {
        session.beginClose()
        if (Looper.myLooper() != Looper.getMainLooper()) runBlocking { reported.await() }
    }
}
