package app.flickwallet.model

import app.flickwallet.core.ChainKind
import app.flickwallet.data.rpc.CleartextGuard
import app.flickwallet.data.rpc.EthServerChecks

object RpcServerSetup {
    fun title(chain: ChainKind) = "Your ${ServerList.label(chain)} server"
    const val URL_LABEL = "RPC URL"
    const val EXAMPLE = "https://eth.example.com"
    const val HELP_FIRST = "Public servers still see your addresses."
    const val CONNECTING = "Connecting…"
    const val OFFLINE = "Offline"
    const val NO_ANSWER = "No answer. Check the URL."
    const val PLAIN_PUBLIC = "Not encrypted. Use https://"
    const val CERT = "Certificate not publicly trusted"
    const val REFUSED = "Refused. Check the key."

    fun notRpc(chain: ChainKind) = ServerList.label(chain).let { n -> "Not ${if (n.first().lowercaseChar() in "aeiou") "an" else "a"} $n RPC server" }

    const val BAD_URL = "Check the URL."

    const val DOWN = "Using public servers"
    const val OFF = "Off"
    const val USE_PUBLIC = "Turn off"
    const val ENTER_FIRST = "Enter a server first"

    fun keep(host: String) = "Keep $host"
    fun forgot(host: String) = "Forgot $host"

    fun wrongChain(chainId: Long, mainnet: Boolean): String {
        val on = when (chainId) {
            1L -> "Mainnet"
            11_155_111L -> "Sepolia"
            17_000L -> "Holesky"
            else -> "Chain $chainId"
        }
        return "$on, not ${if (mainnet) "mainnet" else "Sepolia"}"
    }

    sealed interface Prep {
        data class Go(val url: String) : Prep

        data class AskPlain(val url: String) : Prep
        data class Bad(val message: String) : Prep
    }

    fun normalize(text: String): String {
        val t = text.trim()
        return if (Regex("^[A-Za-z][A-Za-z0-9+.-]*://").containsMatchIn(t)) t else "https://$t"
    }

    private fun parts(url: String): Pair<String, String>? = runCatching {
        val u = java.net.URI(url)
        val scheme = u.scheme?.lowercase() ?: return null
        val host = u.host ?: return null
        scheme to host
    }.getOrNull()

    fun plain(url: String): Boolean = parts(url)?.first.let { it == "http" || it == "ws" }

    fun prepare(text: String, online: Boolean, plainOk: Boolean): Prep {
        val url = normalize(text)
        val (scheme, host) = parts(url) ?: return Prep.Bad(BAD_URL)
        if (scheme !in setOf("https", "wss", "http", "ws")) return Prep.Bad(BAD_URL)
        if (!online) return Prep.Bad(OFFLINE)
        if (scheme == "http" || scheme == "ws") {
            if (!CleartextGuard.allowed(host)) return Prep.Bad(PLAIN_PUBLIC)
            if (!plainOk) return Prep.AskPlain(url)
        }
        return Prep.Go(url)
    }

    fun failure(o: EthServerChecks.Outcome, chain: ChainKind, wrongNetwork: (Long) -> String): String? = when (o) {
        EthServerChecks.Outcome.NoAnswer, EthServerChecks.Outcome.LaterNoAnswer -> NO_ANSWER
        EthServerChecks.Outcome.CertNotTrusted -> CERT
        EthServerChecks.Outcome.Refused -> REFUSED
        EthServerChecks.Outcome.NotRpc -> notRpc(chain)
        is EthServerChecks.Outcome.WrongChain -> wrongNetwork(o.chainId)
        is EthServerChecks.Outcome.Ok -> null
    }

    fun display(url: String): String {
        val u = runCatching { java.net.URI(url) }.getOrNull() ?: return ""
        val host = u.host ?: return ""
        return if (plain(url) && u.port > 0) (if (host.contains(':')) "[$host]:${u.port}" else "$host:${u.port}") else host
    }

    fun encryption(url: String): BtcServerSetup.Encryption =
        if (plain(url)) BtcServerSetup.Encryption(BtcServerSetup.NOT_ENCRYPTED, warn = true)
        else BtcServerSetup.Encryption(BtcServerSetup.ENCRYPTED, warn = false)
}
