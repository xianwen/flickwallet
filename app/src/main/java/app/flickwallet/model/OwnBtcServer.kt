package app.flickwallet.model


import app.flickwallet.data.btc.electrum.ElectrumAddress
import app.flickwallet.data.btc.electrum.ElectrumConnection
data class OwnBtcServer(val host: String, val port: Int, val tls: Boolean, val pin: String?, val on: Boolean) {
    val address: String get() = if (host.contains(':')) "[$host]:$port" else "$host:$port"

    fun encode(): String = listOf("v1", host, port.toString(), if (tls) "tls" else "tcp", pin ?: "", if (on) "on" else "off").joinToString("\n")

    companion object {
        fun decode(s: String): OwnBtcServer? {
            val p = s.split("\n")
            if (p.size < 6 || p[0] != "v1") return null
            val port = p[2].toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
            if (p[1].isBlank()) return null
            val tls = when (p[3]) {
                "tls" -> true
                "tcp" -> if (ElectrumAddress.plainTcpAllowed(p[1])) false else return null
                else -> return null
            }
            return OwnBtcServer(p[1], port, tls, p[4].ifEmpty { null }, p[5] == "on")
        }

        fun load(hasBlob: () -> Boolean, read: () -> String?): OwnBtcLoad {
            if (!runCatching { hasBlob() }.getOrDefault(true)) return OwnBtcLoad.None
            val text = try {
                read() ?: return OwnBtcLoad.None
            } catch (e: Exception) {
                return OwnBtcLoad.Unreadable
            }
            val s = decode(text) ?: return OwnBtcLoad.Unreadable
            val pinOk = s.pin == null || runCatching { ElectrumConnection.normalizePin(s.pin) }.isSuccess
            return if (pinOk) OwnBtcLoad.Ok(s) else OwnBtcLoad.Unreadable
        }
    }
}

sealed interface OwnBtcLoad {
    data object None : OwnBtcLoad

    data class Ok(val server: OwnBtcServer) : OwnBtcLoad

    data object Unreadable : OwnBtcLoad
}

