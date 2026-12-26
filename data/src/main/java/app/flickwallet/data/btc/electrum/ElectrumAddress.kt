package app.flickwallet.data.btc.electrum

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

object ElectrumAddress {
    const val DEFAULT_TLS_PORT = 50002

    sealed interface Parsed {
        data class Ok(val host: String, val port: Int, val portAdded: Boolean, val plainTcp: Boolean) : Parsed

        data class OtherScheme(val scheme: String) : Parsed

        data object Invalid : Parsed
    }

    private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://")
    private val HOST_LABEL = Regex("^[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?$")
    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    fun parse(text: String): Parsed {
        var s = text.replace("\r", "").replace("\n", "").trim()
        if (s.isEmpty()) return Parsed.Invalid
        var plain = false
        SCHEME.find(s)?.let { m ->
            when (m.groupValues[1].lowercase()) {
                "ssl" -> {}
                "tcp" -> plain = true
                else -> return Parsed.OtherScheme(m.groupValues[1].lowercase())
            }
            s = s.substring(m.value.length)
        }
        when {
            s.endsWith(":s", ignoreCase = true) -> s = s.dropLast(2)
            s.endsWith(":t", ignoreCase = true) -> {
                s = s.dropLast(2)
                plain = true
            }
        }
        s = s.trimEnd('/')
        val host: String
        val portText: String?
        if (s.startsWith("[")) {
            val end = s.indexOf(']')
            if (end < 0) return Parsed.Invalid
            host = s.substring(1, end)
            val rest = s.substring(end + 1)
            portText = when {
                rest.isEmpty() -> null
                rest.startsWith(":") -> rest.substring(1)
                else -> return Parsed.Invalid
            }
            if (!isIpv6Literal(host)) return Parsed.Invalid
        } else {
            val parts = s.split(':')
            if (parts.size > 2) return Parsed.Invalid
            host = parts[0]
            portText = parts.getOrNull(1)
            if (!isIpv4Literal(host) && !isHostName(host)) return Parsed.Invalid
        }
        val port = if (portText == null) DEFAULT_TLS_PORT else portText.takeIf { it.isNotEmpty() && it.all(::asciiDigit) && it.length <= 5 }?.toInt() ?: return Parsed.Invalid
        if (port !in 1..65535) return Parsed.Invalid
        return Parsed.Ok(host.lowercase(), port, portText == null, plain)
    }

    fun plainTcpAllowed(host: String): Boolean {
        val h = host.lowercase().removePrefix("[").removeSuffix("]")
        if (isOnion(h)) return false
        if (h.endsWith(".local")) return true
        if (isIpv4Literal(h) || isIpv6Literal(h)) return literal(h)?.let(::isPrivateAddress) == true
        return false
    }

    fun isOnion(host: String): Boolean = host.lowercase().trimEnd('.').endsWith(".onion")

    fun isPrivateAddress(a: InetAddress): Boolean {
        val b = a.address
        return when (a) {
            is Inet4Address -> {
                val o0 = b[0].toInt() and 0xff
                val o1 = b[1].toInt() and 0xff
                o0 == 10 || (o0 == 172 && o1 in 16..31) || (o0 == 192 && o1 == 168)
            }
            is Inet6Address -> {
                val o0 = b[0].toInt() and 0xff
                val o1 = b[1].toInt() and 0xff
                (o0 and 0xfe) == 0xfc || (o0 == 0xfe && (o1 and 0xc0) == 0x80)
            }
            else -> false
        }
    }

    private fun isIpv4Literal(h: String) = IPV4.matches(h) && h.split('.').all { it.toInt() <= 255 }

    private fun isIpv6Literal(h: String): Boolean =
        h.contains(':') && h.all { asciiDigit(it) || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' } && literal(h) is Inet6Address

    private fun literal(h: String): InetAddress? =
        if (isIpv4Literal(h) || (h.contains(':') && h.all { asciiDigit(it) || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' })) {
            runCatching { InetAddress.getByName(h) }.getOrNull()
        } else null

    private fun isHostName(h: String): Boolean {
        if (h.isEmpty() || h.length > 253) return false
        val labels = h.trimEnd('.').split('.')
        if (labels.all { l -> l.all(::asciiDigit) }) return false
        return labels.all { HOST_LABEL.matches(it) }
    }
}

private fun asciiDigit(c: Char) = c in '0'..'9'
