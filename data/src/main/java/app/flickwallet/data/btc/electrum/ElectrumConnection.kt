package app.flickwallet.data.btc.electrum

import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import app.flickwallet.data.diag.Diag
import app.flickwallet.data.json.JsonValue
import okhttp3.internal.tls.OkHostnameVerifier

class ElectrumException(
    val kind: Kind,
    message: String,
    val leafSha256: String? = null,
    cause: Throwable? = null,
    val closedByPeer: Boolean = false,
) : IOException(message, cause) {
    enum class Kind {
        UNREACHABLE,

        NOT_TLS,

        UNTRUSTED,

        PIN_MISMATCH,

        NOT_PRIVATE,

        SERVER,
    }
}

class ElectrumRpcException(val code: Long?, message: String) : Exception(message)

data class ElectrumPeer(val leafSha256: String?, val publiclyTrusted: Boolean)

class ElectrumConnection(
    val host: String,
    val port: Int,
    val tls: Boolean,
    pin: String? = null,
    private val callTimeoutMs: Long = 20_000,
    private val connectTimeoutMs: Int = 15_000,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val socketFactory: SocketFactory = SocketFactory.getDefault(),
    private val publicTrust: () -> X509TrustManager = { platformTrustManager() },
    private val sslContext: () -> SSLContext = { SSLContext.getInstance("TLS") },
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val onHeader: ((JsonValue) -> Unit)? = null,
    private val plainAllowed: (String) -> Boolean = ElectrumAddress::plainTcpAllowed,
) {
    val pin: String? = pin?.let { normalizePin(it) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val nextId = AtomicLong()

    @Volatile private var session: Session? = null
    @Volatile private var failures = 0
    @Volatile private var nextAttemptAt = 0L
    @Volatile private var closed = false

    suspend fun connect(): ElectrumPeer = mutex.withLock { ensure() }.peer

    suspend fun call(method: String, params: List<JsonValue> = emptyList()): JsonValue =
        batch(listOf(method to params)).single().getOrThrow()

    suspend fun batch(calls: List<Pair<String, List<JsonValue>>>): List<Result<JsonValue>> {
        if (calls.isEmpty()) return emptyList()
        val s = mutex.withLock { ensure() }
        val ids = calls.map { nextId.incrementAndGet() }
        val answers = ids.map { id -> CompletableDeferred<JsonValue>().also { s.pending[id] = it } }
        try {
            s.dead?.let { throw it }
            val text = StringBuilder()
            calls.forEachIndexed { i, (method, params) -> text.append(request(ids[i], method, params)).append('\n') }
            val out = withTimeoutOrNull(callTimeoutMs) {
                s.write(text.toString().toByteArray(Charsets.UTF_8))
                answers.map { a ->
                    try {
                        Result.success(a.await())
                    } catch (e: ElectrumRpcException) {
                        Result.failure(e)
                    }
                }
            }
            if (out == null) {
                val e = ElectrumException(ElectrumException.Kind.UNREACHABLE, NO_ANSWER)
                s.fail(e)
                throw e
            }
            return out
        } finally {
            ids.forEach { s.pending.remove(it) }
        }
    }

    fun reset() {
        session?.fail(ElectrumException(ElectrumException.Kind.UNREACHABLE, NO_ANSWER))
        failures = 0
        nextAttemptAt = 0L
    }

    fun close() {
        if (closed) return
        closed = true
        session?.fail(ElectrumException(ElectrumException.Kind.UNREACHABLE, "closed"))
        scope.cancel()
    }

    private suspend fun ensure(): Session {
        session?.takeIf { it.dead == null }?.let { return it }
        if (closed) throw ElectrumException(ElectrumException.Kind.UNREACHABLE, "closed")
        if (now() < nextAttemptAt) throw ElectrumException(ElectrumException.Kind.UNREACHABLE, NO_ANSWER)
        try {
            return open().also {
                session = it
                failures = 0
                nextAttemptAt = 0L
            }
        } catch (e: ElectrumException) {
            failures++
            nextAttemptAt = now() + (BACKOFF_MIN_MS shl (failures - 1).coerceAtMost(6)).coerceAtMost(BACKOFF_MAX_MS)
            throw e
        }
    }

    private suspend fun open(): Session {
        val current = AtomicReference<Socket?>()
        val closeAll = { quietly { current.get()?.close() } }
        val opened = withTimeoutOrNull(connectTimeoutMs.toLong()) {
            blocking(onCancel = { closeAll() }) { openBlocking(current) }
        }
        if (opened == null) {
            closeAll()
            throw ElectrumException(ElectrumException.Kind.UNREACHABLE, NO_ANSWER)
        }
        if (closed) {
            quietly { opened.first.close() }
            throw ElectrumException(ElectrumException.Kind.UNREACHABLE, "closed")
        }
        val s = Session(opened.first, opened.second)
        scope.launch { readLoop(s) }
        return s
    }

    private fun openBlocking(current: AtomicReference<Socket?>): Pair<Socket, ElectrumPeer> {
        if (ElectrumAddress.isOnion(host)) throw ElectrumException(ElectrumException.Kind.UNREACHABLE, NO_ANSWER)
        if (!tls && !plainAllowed(host)) throw ElectrumException(ElectrumException.Kind.NOT_PRIVATE, "Not a private address")
        val all = try {
            resolve(host)
        } catch (e: Exception) {
            throw ElectrumException(ElectrumException.Kind.UNREACHABLE, NO_ANSWER, cause = e)
        }
        val addresses = if (!tls && host.lowercase().endsWith(".local")) {
            all.filter(ElectrumAddress::isPrivateAddress).ifEmpty { throw ElectrumException(ElectrumException.Kind.NOT_PRIVATE, "Not a private address") }
        } else all
        if (addresses.isEmpty()) throw ElectrumException(ElectrumException.Kind.UNREACHABLE, NO_ANSWER)
        var tcp: Socket? = null
        var last: Exception? = null
        for (a in addresses) {
            if (closed) break
            val sock = socketFactory.createSocket()
            current.set(sock)
            try {
                sock.connect(InetSocketAddress(a, port), connectTimeoutMs)
                tcp = sock
                break
            } catch (e: IOException) {
                quietly { sock.close() }
                last = e
            }
        }
        if (tcp == null) throw ElectrumException(ElectrumException.Kind.UNREACHABLE, NO_ANSWER, cause = last)
        tcp.tcpNoDelay = true
        if (!tls) return tcp to ElectrumPeer(null, publiclyTrusted = false)
        return try {
            handshake(tcp, current)
        } catch (e: Exception) {
            quietly { tcp.close() }
            throw e
        }
    }

    private fun handshake(tcp: Socket, current: AtomicReference<Socket?>): Pair<Socket, ElectrumPeer> {
        val tm = RecordingTrustManager(pin, if (pin == null) publicTrust() else null)
        val ssl = try {
            val ctx = sslContext()
            ctx.init(null, arrayOf(tm), null)
            ctx.socketFactory.createSocket(tcp, host, port, true) as SSLSocket
        } catch (e: Exception) {
            throw ElectrumException(ElectrumException.Kind.UNREACHABLE, NO_ANSWER, cause = e)
        }
        current.set(ssl)
        if (isDnsName(host)) {
            quietly { ssl.sslParameters = ssl.sslParameters.apply { serverNames = listOf(SNIHostName(host)) } }
        }
        ssl.soTimeout = connectTimeoutMs
        try {
            ssl.startHandshake()
        } catch (e: IOException) {
            val leaf = tm.leafSha256
            throw when {
                tm.pinMismatch -> ElectrumException(ElectrumException.Kind.PIN_MISMATCH, "Its certificate changed", leaf, e)
                tm.untrusted -> ElectrumException(ElectrumException.Kind.UNTRUSTED, "Not publicly trusted", leaf, e)
                e is SocketTimeoutException -> ElectrumException(ElectrumException.Kind.UNREACHABLE, NO_ANSWER, cause = e)
                leaf == null && e is SSLException -> ElectrumException(ElectrumException.Kind.NOT_TLS, "Not TLS", cause = e)
                else -> ElectrumException(ElectrumException.Kind.UNREACHABLE, NO_ANSWER, cause = e)
            }
        }
        val sessionLeaf = try {
            (ssl.session.peerCertificates.firstOrNull() as? X509Certificate)?.encoded?.let { sha256(it).toHex() }
        } catch (e: javax.net.ssl.SSLPeerUnverifiedException) {
            null
        }
        if (sessionLeaf == null || sessionLeaf != tm.leafSha256) {
            throw ElectrumException(ElectrumException.Kind.UNREACHABLE, NO_ANSWER)
        }
        if (pin != null) {
            if (!MessageDigest.isEqual(sessionLeaf.toByteArray(), pin.toByteArray())) {
                throw ElectrumException(ElectrumException.Kind.PIN_MISMATCH, "Its certificate changed", sessionLeaf)
            }
        } else if (!OkHostnameVerifier.verify(host, ssl.session)) {
            throw ElectrumException(ElectrumException.Kind.UNTRUSTED, "Not publicly trusted", sessionLeaf)
        }
        ssl.soTimeout = 0
        return ssl to ElectrumPeer(sessionLeaf, publiclyTrusted = pin == null)
    }

    private fun readLoop(s: Session) {
        try {
            val input = s.socket.getInputStream()
            val buf = ByteArray(64 * 1024)
            val line = java.io.ByteArrayOutputStream()
            while (true) {
                val n = input.read(buf)
                if (n < 0) throw EOFException()
                var start = 0
                for (i in 0 until n) {
                    if (buf[i] != '\n'.code.toByte()) continue
                    if (line.size() + (i - start) > MAX_LINE_BYTES) throw tooLong()
                    line.write(buf, start, i - start)
                    handleLine(s, line.toByteArray())
                    line.reset()
                    start = i + 1
                }
                if (line.size() + (n - start) > MAX_LINE_BYTES) throw tooLong()
                line.write(buf, start, n - start)
            }
        } catch (e: ElectrumException) {
            s.fail(e)
        } catch (e: Exception) {
            val hungUp = !s.answered && (e is EOFException || e is IOException && e.message?.contains("reset", ignoreCase = true) == true)
            s.fail(ElectrumException(ElectrumException.Kind.UNREACHABLE, NO_ANSWER, cause = e, closedByPeer = hungUp))
        }
    }

    private fun tooLong() = ElectrumException(ElectrumException.Kind.SERVER, "answer too long")

    private fun handleLine(s: Session, bytes: ByteArray) {
        val text = String(bytes, Charsets.UTF_8).trim()
        if (text.isEmpty()) return
        if (!depthWithin(text, MAX_DEPTH)) throw ElectrumException(ElectrumException.Kind.SERVER, "bad answer")
        val v = try {
            JsonValue.parse(text)
        } catch (e: Exception) {
            throw ElectrumException(ElectrumException.Kind.SERVER, "bad answer", cause = e)
        }
        s.answered = true
        when (v) {
            is JsonValue.Arr -> v.items.forEach { handleMessage(s, it) }
            is JsonValue.Obj -> handleMessage(s, v)
            else -> throw ElectrumException(ElectrumException.Kind.SERVER, "bad answer")
        }
    }

    private fun handleMessage(s: Session, m: JsonValue) {
        if (m !is JsonValue.Obj) throw ElectrumException(ElectrumException.Kind.SERVER, "bad answer")
        val id = (m["id"] as? JsonValue.Num)?.raw?.toLongOrNull()
        if (id == null) {
            if (m["method"].stringOrNull == "blockchain.headers.subscribe") {
                val p = m["params"]
                (p as? JsonValue.Arr)?.items?.firstOrNull()?.let { h -> quietly { onHeader?.invoke(h) } }
            }
            return
        }
        val answer = s.pending.remove(id) ?: return
        val error = m["error"]
        when {
            !error.isNull -> {
                val code = (error as? JsonValue.Obj)?.let { (it["code"] as? JsonValue.Num)?.raw?.toLongOrNull() }
                val message = (error as? JsonValue.Obj)?.get("message")?.stringOrNull ?: error.stringOrNull ?: "error"
                answer.completeExceptionally(ElectrumRpcException(code, message))
            }
            "result" !in m.obj -> answer.completeExceptionally(ElectrumException(ElectrumException.Kind.SERVER, "bad answer"))
            else -> answer.complete(m["result"])
        }
    }

    private fun request(id: Long, method: String, params: List<JsonValue>): String =
        "{\"jsonrpc\":\"2.0\",\"id\":$id,\"method\":${JsonValue.toJson(JsonValue.Str(method))},\"params\":${JsonValue.toJson(JsonValue.Arr(params))}}"

    private inner class Session(val socket: Socket, val peer: ElectrumPeer) {
        val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonValue>>()
        private val out: OutputStream = socket.getOutputStream()

        @Volatile var dead: ElectrumException? = null

        @Volatile var answered = false

        suspend fun write(bytes: ByteArray) {
            blocking(onCancel = { fail(ElectrumException(ElectrumException.Kind.UNREACHABLE, NO_ANSWER)) }) {
                try {
                    synchronized(out) {
                        out.write(bytes)
                        out.flush()
                    }
                } catch (e: IOException) {
                    val x = dead ?: ElectrumException(ElectrumException.Kind.UNREACHABLE, NO_ANSWER, cause = e)
                    fail(x)
                    throw x
                }
            }
        }

        fun fail(e: ElectrumException) {
            synchronized(this) {
                if (dead != null) return
                dead = e
            }
            quietly { socket.close() }
            for (id in pending.keys.toList()) pending.remove(id)?.completeExceptionally(e)
        }
    }

    private suspend fun <T> blocking(onCancel: () -> Unit, block: () -> T): T = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { onCancel() }
        scope.launch {
            val r = try {
                Result.success(block())
            } catch (e: Throwable) {
                Result.failure(e)
            }
            if (cont.isActive) cont.resumeWith(r)
        }.invokeOnCompletion { cause ->
            if (cause != null && cont.isActive) cont.resumeWith(Result.failure(ElectrumException(ElectrumException.Kind.UNREACHABLE, "closed")))
        }
    }

    companion object {
        const val NO_ANSWER = "No answer"
        const val MAX_LINE_BYTES = 8 * 1024 * 1024
        private const val MAX_DEPTH = 64
        private const val BACKOFF_MIN_MS = 1_000L
        private const val BACKOFF_MAX_MS = 60_000L

        fun normalizePin(pin: String): String {
            val p = pin.replace(":", "").replace(" ", "").lowercase()
            require(p.length == 64 && p.all { it in '0'..'9' || it in 'a'..'f' }) { "a pin is a SHA-256 in hex" }
            return p
        }

        fun platformTrustManager(): X509TrustManager {
            val f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            f.init(null as KeyStore?)
            return f.trustManagers.filterIsInstance<X509TrustManager>().first()
        }

        internal fun isDnsName(host: String) = host.any { it.isLetter() } && !host.contains(':')

        internal fun depthWithin(text: String, max: Int): Boolean {
            var depth = 0
            var inString = false
            var escaped = false
            for (c in text) {
                if (inString) {
                    when {
                        escaped -> escaped = false
                        c == '\\' -> escaped = true
                        c == '"' -> inString = false
                    }
                    continue
                }
                when (c) {
                    '"' -> inString = true
                    '[', '{' -> if (++depth > max) return false
                    ']', '}' -> depth--
                }
            }
            return true
        }
    }
}

internal class RecordingTrustManager(private val pin: String?, private val delegate: X509TrustManager?) : X509ExtendedTrustManager() {
    @Volatile var leafSha256: String? = null
    @Volatile var pinMismatch = false
    @Volatile var untrusted = false

    private fun check(chain: Array<out X509Certificate>?, viaDelegate: (X509TrustManager) -> Unit) {
        if (chain.isNullOrEmpty()) throw CertificateException("no certificate")
        val sha = sha256(chain[0].encoded).toHex()
        leafSha256 = sha
        if (pin != null) {
            if (!MessageDigest.isEqual(sha.toByteArray(), pin.toByteArray())) {
                pinMismatch = true
                throw CertificateException("certificate does not match the pin")
            }
            return
        }
        val d = delegate ?: run {
            untrusted = true
            throw CertificateException("no trust store")
        }
        try {
            viaDelegate(d)
        } catch (e: Exception) {
            untrusted = true
            throw e as? CertificateException ?: CertificateException(e)
        }
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain) { it.checkServerTrusted(chain, authType) }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = check(chain) {
        if (it is X509ExtendedTrustManager) it.checkServerTrusted(chain, authType, socket) else it.checkServerTrusted(chain, authType)
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = check(chain) {
        if (it is X509ExtendedTrustManager) it.checkServerTrusted(chain, authType, engine) else it.checkServerTrusted(chain, authType)
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("not a server")
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {
        throw CertificateException("not a server")
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
        throw CertificateException("not a server")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = delegate?.acceptedIssuers ?: emptyArray()
}

internal inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (e: Exception) {
        if (Diag.on) Diag.trace("electrum close or listener failed (${e.javaClass.simpleName})")
    }
}
