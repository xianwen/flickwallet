package app.flickwallet.model

import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal suspend fun <T> withOwned(
    release: (T) -> Unit,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    block: suspend () -> T,
): T {
    currentCoroutineContext().ensureActive()
    val made = AtomicReference<Made<T>?>(null)
    try {
        return withContext(dispatcher + NonCancellable) { block().also { made.set(Made(it)) } }
    } catch (e: CancellationException) {
        made.get()?.let { runCatching { release(it.value) } }
        throw e
    }
}

private class Made<T>(val value: T)
