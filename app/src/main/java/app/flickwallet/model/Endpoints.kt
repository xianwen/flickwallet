package app.flickwallet.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.flickwallet.BuildConfig
import app.flickwallet.core.ChainKind
import app.flickwallet.core.security.EndpointSecrets
import app.flickwallet.data.model.EndpointConfig
import app.flickwallet.data.model.EndpointKind
import app.flickwallet.data.rpc.EndpointState
import app.flickwallet.data.rpc.ProbeResult

import app.flickwallet.core.Network
import app.flickwallet.data.rpc.CleartextGuard
import app.flickwallet.data.rpc.EndpointProbe
import app.flickwallet.data.rpc.EthServerChecks
import app.flickwallet.data.rpc.HttpEthServerChecks
import app.flickwallet.data.rpc.OkHttpTransport
enum class Pill { UP, SLOW, RATE_LIMITED, LAGGING, DOWN, WRONG }

class Endpoints(private val model: AppModel, val pool: OwnRpcPool) {
    val chain: ChainKind get() = pool.chain

    private val fileName: String get() = if (chain == ChainKind.ETH) EndpointSecrets.FILE else "flick_endpoint_${chain.name.lowercase()}_v1.bin"

    private val secrets by lazy {
        if (chain == ChainKind.ETH) EndpointSecrets(model.app.noBackupFilesDir)
        else chain.name.lowercase().let { EndpointSecrets(model.app.noBackupFilesDir, "flick_endpoint_${it}_v1.bin", "flick_endpoint_${it}_v1") }
    }

    var ownHost by mutableStateOf<String?>(null)
        private set

    var ownOn by mutableStateOf(false)
        private set

    private var own: EndpointConfig? = null

    private var stored: String? = null

    var ownDisplay by mutableStateOf<String?>(null)
        private set
    var ownPlain by mutableStateOf(false)
        private set

    private var forgotten: String? = null

    suspend fun load() = withContext(Dispatchers.IO) {
        runCatching { model.repo.saveAddedEndpoints(emptyList(), chain) }
        read(if (model.wipeHides(fileName)) null else secrets.load())
        apply()
    }

    private fun read(blob: String?) {
        stored = blob
        val parsed = blob?.let { parseOwn(it) }
        own = parsed?.first
        ownHost = own?.host
        ownOn = parsed?.second ?: false
        val url = blob?.split("\n")?.firstOrNull()
        ownDisplay = url?.let { RpcServerSetup.display(it) }
        ownPlain = url?.let { RpcServerSetup.plain(it) } ?: false
    }

    private fun apply() {
        pool.replace(listOfNotNull(own?.takeIf { ownOn }) + pool.defaults())
    }

    fun states(): List<EndpointState> = pool.states()

    fun ownState(): EndpointState? = states().firstOrNull { it.config.kind == EndpointKind.OWN }

    companion object {
        const val SECURE_URL_ERROR = "Use an https:// address."

        @Suppress("UNUSED_PARAMETER")
        fun ownUrlError(url: String, allowCleartext: Boolean): String? {
            val u = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return SECURE_URL_ERROR
            val host = u.host ?: return SECURE_URL_ERROR
            return when (u.scheme?.lowercase()) {
                "https", "wss" -> null
                "http", "ws" -> if (CleartextGuard.allowed(host)) null else SECURE_URL_ERROR
                else -> SECURE_URL_ERROR
            }
        }

        internal fun encode(url: String, key: String?, on: Boolean) = url + "\n" + (key ?: "") + "\n" + (if (on) "" else "off")

        internal fun parseOwn(stored: String): Pair<EndpointConfig, Boolean> {
            val parts = stored.split("\n", limit = 3)
            val http = parts[0].replaceFirst("wss://", "https://").replaceFirst("ws://", "http://")
            val on = parts.getOrNull(2)?.trim() != "off"
            return EndpointConfig("own", http, http.replaceFirst("http", "ws"), EndpointKind.OWN, 100, 1_000, 10.0, 20) to on
        }
    }

    suspend fun probe(url: String): ProbeResult = withContext(Dispatchers.IO) { pool.probe(url) }

    suspend fun check(url: String) = withContext(Dispatchers.IO) { pool.check(url) }

    private fun config(url: String, p: ProbeResult): EndpointConfig {
        val http = url.replaceFirst("wss://", "https://").replaceFirst("ws://", "http://")
        val ws = if (p.wsHead == true) http.replaceFirst("http", "ws") else null
        return EndpointConfig("own", http, ws, EndpointKind.OWN, p.maxBatch, 100, 10.0, 20)
    }

    suspend fun saveOwn(url: String, p: ProbeResult) = withContext(Dispatchers.IO) {
        require(ownUrlError(url, BuildConfig.ALLOW_CLEARTEXT_ENDPOINTS) == null) { SECURE_URL_ERROR }
        val key = stored?.split("\n")?.getOrNull(1)?.ifEmpty { null }
        val blob = encode(url.trim(), key, on = true)
        secrets.save(blob)
        read(blob)
        own = config(url.trim(), p)
        forgotten = null
        apply()
    }

    suspend fun testNow(): Boolean = withContext(Dispatchers.IO) {
        val url = stored?.split("\n")?.firstOrNull() ?: return@withContext false
        val ok = pool.check(url) is EthServerChecks.Outcome.Ok
        if (ok) ownState()?.health?.reset()
        pool.probeAll()
        ok
    }

    suspend fun turnOff() = setOn(false)

    suspend fun turnOn() = setOn(true)

    private suspend fun setOn(on: Boolean) = withContext(Dispatchers.IO) {
        val s = stored ?: return@withContext
        val parts = s.split("\n", limit = 3)
        val blob = encode(parts[0], parts.getOrNull(1)?.ifEmpty { null }, on)
        secrets.save(blob)
        read(blob)
        apply()
    }

    suspend fun forget(): String? = withContext(Dispatchers.IO) {
        val host = ownHost
        forgotten = stored
        secrets.destroy()
        read(null)
        apply()
        host
    }

    suspend fun undoForget() = withContext(Dispatchers.IO) {
        val blob = forgotten ?: return@withContext
        secrets.save(blob)
        forgotten = null
        read(blob)
        apply()
    }

    suspend fun resetAll() = withContext(Dispatchers.IO) {
        secrets.destroy()
        forgotten = null
        read(null)
        apply()
    }
}

internal class EthOwnRpc(private val model: AppModel) : OwnRpcPool {
    override val chain = ChainKind.ETH

    override fun defaults() = DebugEndpoints.override(model.net.defaultEndpoints)

    override fun replace(list: List<EndpointConfig>) = model.replaceEthEndpoints(list)

    override fun states(): List<EndpointState> = model.ethEngineOrNull?.endpointStates.orEmpty()

    override suspend fun check(url: String) = HttpEthServerChecks().run(url, model.net.chainId) {}

    override suspend fun probe(url: String): ProbeResult {
        val ws = url.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://")
        return runCatching { EndpointProbe(OkHttpTransport()).probe(url, ws, model.net.chainId, wsWaitMs = 5_000) }
            .getOrElse { ProbeResult(model.net.chainId, 0, 0, 1, null) }
    }

    override suspend fun probeAll() = model.probeEthServers()

    override fun wrongNetwork(chainId: Long) = RpcServerSetup.wrongChain(chainId, model.coreNetwork == Network.MAINNET)
}
