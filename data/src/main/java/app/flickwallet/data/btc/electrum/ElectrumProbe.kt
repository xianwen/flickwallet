package app.flickwallet.data.btc.electrum

import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CancellationException
import app.flickwallet.core.Network
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.json.jStr

class ElectrumProbe(
    private val now: () -> Long = System::currentTimeMillis,
    private val socketFactory: SocketFactory = SocketFactory.getDefault(),
    private val publicTrust: () -> X509TrustManager = { ElectrumConnection.platformTrustManager() },
    private val sslContext: () -> SSLContext = { SSLContext.getInstance("TLS") },
    private val resolve: (String) -> List<java.net.InetAddress> = { java.net.InetAddress.getAllByName(it).toList() },
    private val stepMs: Long = STEP_MS,
    private val plainAllowed: (String) -> Boolean = ElectrumAddress::plainTcpAllowed,
) {
    sealed interface ConnectResult {
        data object NoAnswer : ConnectResult

        data object AnsweredWithoutTls : ConnectResult

        data object NotPrivate : ConnectResult
        data class PublicTrust(val sha256: String) : ConnectResult

        data class SelfSigned(val sha256: String) : ConnectResult
        data class PinMatch(val sha256: String) : ConnectResult
        data class PinMismatch(val newSha256: String) : ConnectResult
        data object PlainTcp : ConnectResult
    }

    sealed interface VersionResult {
        data class Ok(val version: String) : VersionResult
        data object NotElectrum : VersionResult
        data object NoAnswer : VersionResult
    }

    sealed interface NetworkResult {
        data class Ok(val tip: Long) : NetworkResult

        data class WrongNetwork(val name: String) : NetworkResult

        data class Syncing(val tip: Long) : NetworkResult
        data object NotElectrum : NetworkResult
        data object NoAnswer : NetworkResult
    }

    private var connection: ElectrumConnection? = null

    suspend fun connect(host: String, port: Int, tls: Boolean, pin: String?): ConnectResult {
        connection?.close()
        val normalizedPin = pin?.let { ElectrumConnection.normalizePin(it) }
        val c = ElectrumConnection(
            host, port, tls, normalizedPin,
            callTimeoutMs = stepMs, connectTimeoutMs = stepMs.toInt(),
            socketFactory = socketFactory, publicTrust = publicTrust, sslContext = sslContext, resolve = resolve, plainAllowed = plainAllowed,
        )
        connection = c
        val peer = try {
            c.connect()
        } catch (e: ElectrumException) {
            return when (e.kind) {
                ElectrumException.Kind.NOT_TLS -> ConnectResult.AnsweredWithoutTls
                ElectrumException.Kind.NOT_PRIVATE -> ConnectResult.NotPrivate
                ElectrumException.Kind.UNTRUSTED -> e.leafSha256?.let { ConnectResult.SelfSigned(it) } ?: ConnectResult.NoAnswer
                ElectrumException.Kind.PIN_MISMATCH -> e.leafSha256?.let { ConnectResult.PinMismatch(it) } ?: ConnectResult.NoAnswer
                else -> ConnectResult.NoAnswer
            }
        }
        val sha = peer.leafSha256
        return when {
            !tls -> ConnectResult.PlainTcp
            sha == null -> ConnectResult.NoAnswer
            normalizedPin != null -> ConnectResult.PinMatch(sha)
            else -> ConnectResult.PublicTrust(sha)
        }
    }

    suspend fun serverVersion(): VersionResult {
        val c = connection ?: return VersionResult.NoAnswer
        return try {
            val r = c.call("server.version", listOf(jStr(CLIENT_NAME), jStr(PROTOCOL_VERSION)))
            val software = (r as? JsonValue.Arr)?.items?.firstOrNull()?.stringOrNull
            if (software == null) VersionResult.NotElectrum else VersionResult.Ok(clean(software))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ElectrumException) {
            if (e.kind == ElectrumException.Kind.UNREACHABLE && !e.closedByPeer) VersionResult.NoAnswer else VersionResult.NotElectrum
        } catch (e: Exception) {
            VersionResult.NotElectrum
        }
    }

    suspend fun network(expected: Network): NetworkResult {
        val c = connection ?: return NetworkResult.NoAnswer
        return try {
            val genesis = BlockHeader.parse(c.call("blockchain.block.header", listOf(JsonValue.Num("0"))).string).hash
            val name = GENESIS[genesis] ?: "unknown"
            if (genesis != expectedGenesis(expected)) return NetworkResult.WrongNetwork(name)
            val tip = (c.call("blockchain.headers.subscribe")["height"] as? JsonValue.Num)?.raw?.toLongOrNull()
                ?: return NetworkResult.NotElectrum
            if (syncing(expected, tip, now())) NetworkResult.Syncing(tip) else NetworkResult.Ok(tip)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ElectrumException) {
            if (e.kind == ElectrumException.Kind.UNREACHABLE) NetworkResult.NoAnswer else NetworkResult.NotElectrum
        } catch (e: Exception) {
            NetworkResult.NotElectrum
        }
    }

    fun close() {
        connection?.close()
        connection = null
    }

    companion object {
        const val STEP_MS = 15_000L
        const val CLIENT_NAME = "Flick"
        const val PROTOCOL_VERSION = "1.4"

        const val MAINNET_GENESIS = "000000000019d6689c085ae165831e934ff763ae46a2a6c172b3f1b60a8ce26f"
        const val TESTNET4_GENESIS = "00000000da84f2bafbbc53dee25a72ae507ff4914b867c565be350b0da8bf043"
        private val GENESIS = mapOf(
            MAINNET_GENESIS to "mainnet",
            TESTNET4_GENESIS to "testnet4",
            "000000000933ea01ad0ee984209779baaec3ced90fa3f408719526f8d77f4943" to "testnet3",
            "00000008819873e925422c1ff0f99f7cc9bbb232af63a077a480a3633bee1ef6" to "signet",
            "0f9188f13cb7b2c71f2a335e3a4fc328bf5beb436012afca590b1a11466e2206" to "regtest",
        )

        fun expectedGenesis(network: Network) = if (network == Network.MAINNET) MAINNET_GENESIS else TESTNET4_GENESIS

        private class Checkpoint(val height: Long, val atMs: Long)

        private val MAINNET_CHECKPOINT = Checkpoint(950_000, 1_779_148_800_000)

        private val TESTNET4_CHECKPOINT = Checkpoint(100_000, 1_759_190_400_000)

        private const val SLOW_BLOCK_MS = 660_000L
        private const val MAX_BEHIND = 2_016L

        fun syncing(network: Network, tip: Long, nowMs: Long): Boolean {
            val cp = if (network == Network.MAINNET) MAINNET_CHECKPOINT else TESTNET4_CHECKPOINT
            if (tip < cp.height) return true
            val expected = cp.height + ((nowMs - cp.atMs).coerceAtLeast(0) / SLOW_BLOCK_MS)
            return tip < expected - MAX_BEHIND
        }

        private fun clean(s: String) = s.filter { !it.isISOControl() }.take(80)
    }
}
