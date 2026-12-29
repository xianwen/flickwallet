package app.flickwallet.model

import androidx.annotation.StringRes
import kotlinx.coroutines.CancellationException
import app.flickwallet.R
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

    val TITLE: String get() = AppText(R.string.server_btc_title)
    val ONLY_YOURS: String get() = AppText(R.string.server_btc_only_yours)
    val ENCRYPTED: String get() = AppText(R.string.server_connected_encrypted)
    val NOT_ENCRYPTED: String get() = AppText(R.string.server_connected_not_encrypted)

    data class Encryption(val text: String, val warn: Boolean)

    fun encryption(s: OwnBtcServer): Encryption =
        if (!s.tls) Encryption(NOT_ENCRYPTED, warn = true) else Encryption(ENCRYPTED, warn = false)
    val OFF: String get() = AppText(R.string.server_off)

    val OFFLINE: String get() = FieldProblem.OFFLINE.text
    val NO_ANSWER: String get() = AppText(R.string.server_btc_no_answer)
    val PLAIN_PUBLIC: String get() = AppText(R.string.server_btc_plain_public)
    val NOT_ELECTRUM: String get() = AppText(R.string.server_btc_not_electrum)
    val SYNCING: String get() = AppText(R.string.server_btc_syncing)

    val ONION: String get() = FieldProblem.ONION.text
    val BAD_HOST: String get() = FieldProblem.BAD_HOST.text
    val BAD_PORT: String get() = FieldProblem.BAD_PORT.text

    enum class Field { HOST, PORT, BOTH }

    enum class FieldProblem(@StringRes private val words: Int, val field: Field?) {
        OFFLINE(R.string.server_offline, null),
        ONION(R.string.server_btc_onion, Field.HOST),
        BAD_HOST(R.string.server_btc_bad_host, Field.HOST),
        BAD_PORT(R.string.server_btc_bad_port, Field.PORT);

        val text: String get() = AppText(words)
    }

    data class Failure(val text: String, val field: Field?) {
        companion object {
            fun of(p: FieldProblem) = Failure(p.text, p.field)
            fun of(o: Outcome.Failed) = Failure(o.message, Field.BOTH)
        }
    }

    fun stripScheme(hostText: String): String {
        val t = hostText.trim()
        val m = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://").find(t) ?: return t
        return if (m.groupValues[1].lowercase() in setOf("ssl", "tcp")) t else t.substring(m.range.last + 1)
    }

    val CERT_QUESTION: String get() = AppText(R.string.server_cert_question)
    val PLAIN_WARNING: String get() = AppText(R.string.server_plain_warning)

    val CHANGED_QUESTION: String get() = AppText(R.string.server_cert_changed_question)
    val CHANGED_FAKE: String get() = AppText(R.string.server_cert_changed_fake)
    val NO_CANCEL: String get() = AppText(R.string.server_cert_no_cancel)
    val TRUST: String get() = AppText(R.string.server_cert_trust)
    val FORGET: String get() = AppText(R.string.server_forget)
    val HOST_LABEL: String get() = AppText(R.string.server_btc_host)

    val SCROLL_FINGERPRINT: String get() = AppText(R.string.server_cert_scroll)

    val HOW_TO_FIND: String get() = AppText(R.string.server_cert_how_to_find)
    val HELP_TITLE: String get() = AppText(R.string.server_cert_help_title)

    fun downSince(sinceMs: Long?, nowMs: Long): String? = sinceMs?.let { AppText(R.string.server_down_since, ServerList.when_(it, nowMs)) }

    fun downSaid(since: String?): String = listOfNotNull(ServerList.RowPill.DOWN.word, since).joinToString(" ")
    val HELP_COPY: String get() = AppText(R.string.server_copy)

    fun fingerprintCommand(port: Int): String =
        "openssl s_client -connect localhost:$port </dev/null 2>/dev/null | openssl x509 -noout -fingerprint -sha256"

    fun fingerprintCommandShown(port: Int): String = fingerprintCommand(port).replace("-", "-\u2060").replace("/", "/\u2060")

    val DOWN_TEXT: String get() = AppText(R.string.server_sending_paused)

    val CONNECT_ANYWAY: String get() = AppText(R.string.server_connect_unencrypted)

    val CONFIRM_TITLE: String get() = AppText(R.string.server_btc_confirm_public)

    val UNREADABLE: String get() = AppText(R.string.server_unreadable)
    val UNREADABLE_ROW: String get() = AppText(R.string.server_unreadable_row)
    val SET_UP_AGAIN: String get() = AppText(R.string.server_set_up_again)
    val UNREADABLE_SHEET: String get() = AppText(R.string.server_unreadable_sheet)

    val UNDO: String get() = AppText(R.string.server_undo)
    val CANCEL: String get() = AppText(R.string.server_cancel)
    val CONNECT: String get() = AppText(R.string.server_connect)
    val USE_PUBLIC_SERVERS: String get() = AppText(R.string.server_use_public)
    val TRY_NOW: String get() = AppText(R.string.server_try_now)
    val PORT_LABEL: String get() = AppText(R.string.server_port)
    val CHANGE: String get() = AppText(R.string.server_change)

    fun fingerprintSaid(sha256: String): String = AppText(R.string.server_fingerprint_spoken, fingerprintSpoken(sha256))

    fun address(host: String, port: Int): String = if (host.contains(':')) "[$host]:$port" else "$host:$port"

    @Suppress("UNUSED_PARAMETER")
    fun connecting(host: String) = AppText(R.string.server_connecting)
    fun keep(host: String) = AppText(R.string.server_keep, host)
    fun forgot(host: String) = AppText(R.string.server_forgot, host)

    fun wrongNetwork(name: String, expected: Network): String {
        val on = when (name) {
            "testnet3", "testnet4", "testnet" -> "Testnet"
            "unknown" -> AppText(R.string.server_another_network)
            else -> name.replaceFirstChar { it.uppercase() }
        }
        return AppText(if (expected == Network.MAINNET) R.string.server_wrong_not_mainnet else R.string.server_wrong_not_testnet4, on)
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

    fun fieldProblem(hostText: String, portText: String, online: Boolean): FieldProblem? {
        val host = stripScheme(hostText)
        if (ElectrumAddress.isOnion(host)) return FieldProblem.ONION
        val port = portText.trim()
        if (port.isNotEmpty() && (port.toIntOrNull() ?: 0) !in 1..65_535) return FieldProblem.BAD_PORT
        if (target(hostText, portText) == null) return FieldProblem.BAD_HOST
        if (!online) return FieldProblem.OFFLINE
        return null
    }

    fun fieldError(hostText: String, portText: String, online: Boolean): String? = fieldProblem(hostText, portText, online)?.text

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
