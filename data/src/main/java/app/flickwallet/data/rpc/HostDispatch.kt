package app.flickwallet.data.rpc

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import app.flickwallet.data.net.BatchExchange
import app.flickwallet.data.net.RetryAfter
import app.flickwallet.data.sync.DispatchLedger
import app.flickwallet.sync.provider.DispatchWindow
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.RequestBody
import okio.BufferedSink

internal class HostDispatch(private val root: () -> File, scope: CoroutineScope, private val clock: Clock) {
    private class Host(val ledger: DispatchLedger, val window: DispatchWindow)
    private val hosts = mutableMapOf<String, Host>()
    private var closed = false

    init {
        checkNotNull(scope.coroutineContext[Job]).invokeOnCompletion {
            Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext) {
                synchronized(hosts) {
                    closed = true
                    hosts.values.forEach { it.ledger.close() }
                    hosts.clear()
                }
            }
        }
    }

    private fun host(exchange: BatchExchange): Host = synchronized(hosts) {
        check(!closed)
        hosts.getOrPut(exchange.host) {
            val key = MessageDigest.getInstance("SHA-256").digest(exchange.host.toByteArray())
                .joinToString("") { "%02x".format(it) }
            val ledger = DispatchLedger(File(root(), "$key.db"))
            val limits = DispatchWindow.Limits(exchange.burst, exchange.maxBatch, 0, OkHttpTransport.MAX_BYTES.toInt(),
                emptyMap(), slots = 4)
            Host(ledger, DispatchWindow(limits, ledger, clock::nowMs))
        }
    }

    private fun now() = clock.monoMs()

    suspend fun prepare(exchange: BatchExchange): Lease {
        val deadline = now() + exchange.timeoutMs
        var acquired: Lease? = null
        try {
            return withContext(Dispatchers.IO) {
                val host = host(exchange)
                val window = host.window
                val claim = window.submit(DispatchWindow.lane(), Long.MAX_VALUE, exchange.methods, exchange.byteCount)
                try {
                    var reservation: DispatchWindow.Reservation? = null
                    while (reservation == null) {
                        val hold = window.waitForHost()
                        if (hold > 0) throw RpcException.RateLimited(hold)
                        if (now() >= deadline) throw RpcException.WindowFull(0)
                        reservation = window.prepare(claim)
                        if (reservation == null) delay(25)
                    }
                    Lease.bind(window, claim, reservation, host.ledger, clock, deadline).also { acquired = it }
                } catch (failure: Throwable) {
                    window.retire(claim)
                    throw failure
                }
            }
        } catch (failure: Throwable) {
            acquired?.finish()
            throw failure
        }
    }

    class Unsent : IOException("Dispatch superseded")

    internal class Lease private constructor(
        private val window: DispatchWindow, private val claim: DispatchWindow.Claim,
        private var reservation: DispatchWindow.Reservation, private val ledger: DispatchLedger, private val clock: Clock,
        private val deadline: Long,
    ) {
        private var available = true

        @Synchronized private fun start(): Boolean {
            if (!available) return false
            available = false
            if (clock.monoMs() >= deadline) throw Unsent()
            if (reservation.start()) return true
            reservation = window.prepare(claim) ?: throw Unsent()
            if (clock.monoMs() >= deadline || !reservation.start()) throw Unsent()
            return true
        }

        fun connected(client: OkHttpClient) = client.newBuilder()
            .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
            .addInterceptor { chain ->
                val request = chain.request()
                val body = checkNotNull(request.body)
                val once = object : RequestBody() {
                    override fun isOneShot() = true
                    override fun contentType() = body.contentType()
                    override fun contentLength() = body.contentLength()
                    override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
                }
                chain.proceed(request.newBuilder().post(once).build())
            }
            .addNetworkInterceptor { chain ->
                try {
                    if (chain.call().isCanceled() || !start()) throw IOException("Dispatch superseded")
                } catch (failure: RuntimeException) {
                    throw IOException("Could not reserve provider dispatch", failure)
                }
                val response = try {
                    chain.proceed(chain.request())
                } catch (failure: Throwable) {
                    reservation.received(null)
                    throw failure
                }
                try {
                    reservation.received(if (response.code == 429) RetryAfter.ms(response.headers) ?: 10_000L else null)
                } catch (failure: Throwable) {
                    response.close()
                    throw IOException("Could not persist provider hold", failure)
                }
                val connection = response.header("Connection")
                if (response.protocol == Protocol.HTTP_1_0 &&
                    !connection.equals("close", true) && !connection.equals("keep-alive", true)
                ) {
                    try {
                        checkNotNull(chain.connection()).socket().shutdownOutput()
                    } catch (failure: Exception) {
                        response.close()
                        throw IOException("Could not retire nonpersistent connection", failure)
                    }
                }
                response
            }.build()

        suspend fun finish() = withContext(NonCancellable + Dispatchers.IO) {
            synchronized(this@Lease) {
                available = false
                reservation.unsent()
            }
            window.retire(claim)
            ledger.acknowledge(reservation.id)
            if (reservation.id % 64L == 0L) ledger.compact(clock.nowMs())
        }

        companion object {
            fun bind(window: DispatchWindow, claim: DispatchWindow.Claim, reservation: DispatchWindow.Reservation,
                ledger: DispatchLedger, clock: Clock, deadline: Long) = Lease(window, claim, reservation, ledger, clock, deadline)
        }
    }
}
