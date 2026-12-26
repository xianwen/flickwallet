package app.flickwallet.model

import kotlinx.coroutines.CancellationException
import app.flickwallet.core.Network
import app.flickwallet.data.btc.electrum.ElectrumAddress
import app.flickwallet.data.btc.electrum.ElectrumProbe
import app.flickwallet.data.btc.electrum.ElectrumProbe.ConnectResult
import app.flickwallet.data.btc.electrum.ElectrumProbe.NetworkResult
import app.flickwallet.data.btc.electrum.ElectrumProbe.VersionResult

object BtcServerSetup {
    interface Probe {
        suspend fun connect(host: String, port: Int, tls: Boolean, pin: String?): ConnectResult
        suspend fun version(): VersionResult
        suspend fun network(): NetworkResult
        fun close()
    }

    class RealProbe(private val network: Network, private val p: ElectrumProbe = ElectrumProbe()) : Probe {
        override suspend fun connect(host: String, port: Int, tls: Boolean, pin: String?) = p.connect(host, port, tls, pin)
        override suspend fun version() = p.serverVersion()
        override suspend fun network() = p.network(network)
        override fun close() = p.close()
    }

    sealed interface Outcome {
        data class Connected(val server: OwnBtcServer) : Outcome

        data class AskCert(val host: String, val port: Int, val sha256: String, val changed: Boolean = false) : Outcome

        data class AskPlain(val host: String, val port: Int) : Outcome

        data class Failed(val message: String) : Outcome
    }

    const val TITLE = "Your Bitcoin server"
    const val ONLY_YOURS = "If down, Bitcoin sending pauses."
    const val ENCRYPTED = "Connected, encrypted"
    const val NOT_ENCRYPTED = "Connected, not encrypted"

    data class Encryption(val text: String, val warn: Boolean)

    fun encryption(s: OwnBtcServer): Encryption =
        if (!s.tls) Encryption(NOT_ENCRYPTED, warn = true) else Encryption(ENCRYPTED, warn = false)
    const val OFF = "Off"

    const val OFFLINE = "Offline"
    const val NO_ANSWER = "No answer. Check host and port."
    const val PLAIN_PUBLIC = "Not encrypted. Use its TLS port."
    const val NOT_ELECTRUM = "Not an Electrum server"
    const val SYNCING = "Still syncing"

    const val ONION = "Flick cannot reach .onion addresses"
    const val BAD_HOST = "Check the host."
    const val BAD_PORT = "Port must be 1 to 65535."

    enum class Field { HOST, PORT, BOTH }

    fun errorField(message: String?): Field? = when (message) {
        null, OFFLINE -> null
        BAD_HOST, ONION -> Field.HOST
        BAD_PORT -> Field.PORT
        else -> Field.BOTH
    }

    fun stripScheme(hostText: String): String {
        val t = hostText.trim()
        val m = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://").find(t) ?: return t
        return if (m.groupValues[1].lowercase() in setOf("ssl", "tcp")) t else t.substring(m.range.last + 1)
    }

    const val CERT_QUESTION = "Does your server show this fingerprint?"
    const val PLAIN_WARNING = "Anyone on this network will see your addresses and balances."

    const val CHANGED_QUESTION = "Does your server show this new fingerprint?"
    const val CHANGED_FAKE = "A fake server causes this too."
    const val NO_CANCEL = "No, cancel"
    const val TRUST = "Yes, trust it"
    const val FORGET = "Forget"
    const val HOST_LABEL = "Electrum host"

    const val SCROLL_FINGERPRINT = "Scroll to see the whole fingerprint."

    const val HOW_TO_FIND = "How to find it"
    const val HELP_TITLE = "Run on your server"

    fun downSince(sinceMs: Long?, nowMs: Long): String? = sinceMs?.let { "since ${ServerList.when_(it, nowMs)}" }

    fun downSaid(since: String?): String = listOfNotNull(ServerList.RowPill.DOWN.word, since).joinToString(" ")
    const val HELP_COPY = "Copy"

    fun fingerprintCommand(port: Int): String =
        "openssl s_client -connect localhost:$port </dev/null 2>/dev/null | openssl x509 -noout -fingerprint -sha256"

    fun fingerprintCommandShown(port: Int): String = fingerprintCommand(port).replace("-", "-\u2060").replace("/", "/\u2060")

    const val DOWN_TEXT = "Sending paused"

    const val CONNECT_ANYWAY = "Connect unencrypted"

    const val CONFIRM_TITLE = "Public servers will see your Bitcoin addresses"

    const val UNREADABLE = "Saved server unreadable"
    const val UNREADABLE_ROW = "Unreadable"
    const val SET_UP_AGAIN = "Set up again"
    const val UNREADABLE_SHEET = "Saved server unreadable. Sending paused."

    fun address(host: String, port: Int): String = if (host.contains(':')) "[$host]:$port" else "$host:$port"

    @Suppress("UNUSED_PARAMETER")
    fun connecting(host: String) = "Connecting…"
    fun keep(host: String) = "Keep $host"
    fun forgot(host: String) = "Forgot $host"

    fun wrongNetwork(name: String, expected: Network): String {
        val on = when (name) {
            "testnet3", "testnet4", "testnet" -> "Testnet"
            "unknown" -> "Another network"
            else -> name.replaceFirstChar { it.uppercase() }
        }
        return "$on, not ${if (expected == Network.MAINNET) "mainnet" else "testnet4"}"
    }

    fun fingerprintLines(sha256: String): List<String> =
        sha256.lowercase().filter { it.isLetterOrDigit() }.uppercase().chunked(2).chunked(8).map { it.joinToString(":") }

    fun fingerprintSpoken(sha256: String): String =
        fingerprintLines(sha256).joinToString(". ") { it.replace(":", " ") }

    fun splitPaste(hostText: String, portText: String): Pair<String, String> {
        val t = hostText.trim()
        if (!t.contains(':') && !t.contains("//")) return hostText to portText
        val p = ElectrumAddress.parse(t).let { if (it is ElectrumAddress.Parsed.OtherScheme) ElectrumAddress.parse(stripScheme(t)).takeIf { o -> o is ElectrumAddress.Parsed.Ok && !o.portAdded } ?: it else it }
        return if (p is ElectrumAddress.Parsed.Ok) p.host to (if (p.portAdded) portText else p.port.toString()) else hostText to portText
    }

    fun target(hostText: String, portText: String): Pair<String, List<Int>>? = run {
        val host = stripScheme(hostText).removePrefix("[").removeSuffix("]").lowercase()
        val p = ElectrumAddress.parse(if (host.contains(':')) "[$host]" else host)
        if (p !is ElectrumAddress.Parsed.Ok) return null
        val port = portText.trim()
        val ports = if (port.isEmpty()) listOf(50_002, 50_001) else listOf(port.toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null)
        p.host to ports
    }

    fun fieldError(hostText: String, portText: String, online: Boolean): String? {
        val host = stripScheme(hostText)
        if (ElectrumAddress.isOnion(host)) return ONION
        val port = portText.trim()
        if (port.isNotEmpty() && (port.toIntOrNull() ?: 0) !in 1..65_535) return BAD_PORT
        if (target(hostText, portText) == null) return BAD_HOST
        if (!online) return OFFLINE
        return null
    }

    suspend fun connect(probe: Probe, network: Network, host: String, ports: List<Int>, pin: String? = null, plainOk: Boolean = false): Outcome {
        try {
            var last: Outcome = Outcome.Failed(NO_ANSWER)
            for (port in ports) {
                if (plainOk) return checks(probe, network, host, port, tls = false, pin = null, plain = true) ?: continue
                when (val c = probe.connect(host, port, tls = true, pin = pin)) {
                    ConnectResult.NoAnswer -> last = Outcome.Failed(NO_ANSWER)
                    ConnectResult.AnsweredWithoutTls -> return if (ElectrumAddress.plainTcpAllowed(host)) Outcome.AskPlain(host, port) else Outcome.Failed(PLAIN_PUBLIC)
                    is ConnectResult.SelfSigned -> return Outcome.AskCert(host, port, c.sha256)
                    is ConnectResult.PinMismatch -> return Outcome.AskCert(host, port, c.newSha256, changed = true)
                    is ConnectResult.PublicTrust -> return afterConnect(probe, network, OwnBtcServer(host, port, tls = true, pin = null, on = true))
                    is ConnectResult.PinMatch -> return afterConnect(probe, network, OwnBtcServer(host, port, tls = true, pin = c.sha256, on = true))
                    ConnectResult.NotPrivate -> return Outcome.Failed(PLAIN_PUBLIC)
                    ConnectResult.PlainTcp -> return afterConnect(probe, network, OwnBtcServer(host, port, tls = false, pin = null, on = true))
                }
            }
            return last
        } catch (e: CancellationException) {
            throw e
        } finally {
            probe.close()
        }
    }

    private suspend fun checks(probe: Probe, network: Network, host: String, port: Int, tls: Boolean, pin: String?, plain: Boolean): Outcome? =
        when (probe.connect(host, port, tls, pin)) {
            ConnectResult.PlainTcp -> afterConnect(probe, network, OwnBtcServer(host, port, tls = false, pin = null, on = true))
            ConnectResult.NotPrivate -> Outcome.Failed(PLAIN_PUBLIC)
            else -> if (plain) Outcome.Failed(NO_ANSWER) else null
        }

    private suspend fun afterConnect(probe: Probe, network: Network, s: OwnBtcServer): Outcome {
        when (probe.version()) {
            VersionResult.NotElectrum -> return Outcome.Failed(NOT_ELECTRUM)
            VersionResult.NoAnswer -> return Outcome.Failed(NO_ANSWER)
            is VersionResult.Ok -> Unit
        }
        return when (val n = probe.network()) {
            is NetworkResult.Ok -> Outcome.Connected(s)
            is NetworkResult.WrongNetwork -> Outcome.Failed(wrongNetwork(n.name, network))
            is NetworkResult.Syncing -> Outcome.Failed(SYNCING)
            NetworkResult.NotElectrum -> Outcome.Failed(NOT_ELECTRUM)
            NetworkResult.NoAnswer -> Outcome.Failed(NO_ANSWER)
        }
    }
}
