package app.flickwallet.data.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class BatchLifetime internal constructor(
    private val scope: CoroutineScope,
    private val mailbox: BatchMailbox,
    private val driver: WorkDriver,
) {
    private var pump: Job? = null
    private var closing: Job? = null
    private var poll: Job? = null
    private var window: Job? = null
    @Volatile var foreground = false
        private set
    val inWindow get() = window?.isActive == true
    val polling get() = poll?.isActive == true

    fun resume(prepare: () -> Unit, read: (suspend () -> Unit)?, check: suspend () -> Unit) {
        foreground = true
        closing?.cancel()
        closing = null
        window?.cancel()
        window = null
        driver.resume()
        driver.start()
        prepare()
        scope.launch { runCatching { if (read != null) read() else check() } }
    }

    fun <S> subscribe(open: () -> S, collect: suspend (S) -> Unit, start: (S) -> Unit) {
        if (pump?.isActive == true) return
        val stream = open()
        pump = scope.launch { collect(stream) }
        start(stream)
    }

    fun background(
        graceMs: Long, windowMs: Long, everyMs: Long, close: () -> Unit, closed: () -> Unit,
        cost: () -> Int, pass: suspend () -> Unit,
    ) {
        foreground = false
        driver.onBackground()
        closing?.cancel()
        closing = scope.launch {
            delay(graceMs)
            close()
            stopPolling()
            pump?.cancel()
            pump = null
            closed()
        }
        window?.cancel()
        window = scope.launch {
            repeat((windowMs / everyMs).toInt()) {
                delay(everyMs)
                if (mailbox.members.isNotEmpty()) {
                    try {
                        mailbox.periodic(cost(), pass)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                    }
                }
            }
            if (!foreground) driver.stopShared()
        }
    }

    fun startPolling(
        started: () -> Unit, read: suspend () -> Unit, failure: (Throwable) -> Unit, outstanding: suspend () -> Boolean,
    ) {
        if (polling) return
        started()
        poll = scope.launch {
            while (isActive) {
                runCatching { read() }.onFailure {
                    if (it is CancellationException && !isActive) throw it
                    failure(it)
                }
                delay(if (outstanding()) 12_000 else 30_000)
            }
        }
    }

    fun stopPolling() {
        poll?.cancel()
        poll = null
    }

    fun reconnect(read: suspend (Long) -> Unit) {
        val id = mailbox.reconnect(foreground) ?: return
        scope.launch { runCatching { read(id) } }
    }

    fun stop(close: () -> Unit) {
        closing?.cancel()
        window?.cancel()
        close()
        pump?.cancel()
        pump = null
        stopPolling()
        driver.cancelAll()
    }
}
