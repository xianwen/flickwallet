package app.flickwallet.model

import app.flickwallet.R
import app.flickwallet.core.ChainKind
import app.flickwallet.data.rpc.CleartextGuard
import app.flickwallet.data.rpc.EthServerChecks

object RpcServerSetup {
    fun title(chain: ChainKind) = AppText(R.string.server_rpc_title, ServerList.label(chain))
    val URL_LABEL: String get() = AppText(R.string.server_rpc_url)
    const val EXAMPLE = "https://eth.example.com"
    val HELP_FIRST: String get() = AppText(R.string.server_public_still_see)
    val CONNECTING: String get() = AppText(R.string.server_connecting)
    val OFFLINE: String get() = AppText(R.string.server_offline)
    val NO_ANSWER: String get() = AppText(R.string.server_rpc_no_answer)
    val PLAIN_PUBLIC: String get() = AppText(R.string.server_rpc_plain_public)
    val CERT: String get() = AppText(R.string.server_cert_not_trusted)
    val REFUSED: String get() = AppText(R.string.server_rpc_refused)

    fun notRpc(chain: ChainKind) = ServerList.label(chain).let { n ->
        AppText(if (n.first().lowercaseChar() in "aeiou") R.string.server_rpc_not_rpc_an else R.string.server_rpc_not_rpc_a, n)
    }

    val BAD_URL: String get() = AppText(R.string.server_rpc_bad_url)

    val DOWN: String get() = AppText(R.string.server_using_public)
    val OFF: String get() = AppText(R.string.server_off)
    val USE_PUBLIC: String get() = AppText(R.string.server_rpc_turn_off)
    val ENTER_FIRST: String get() = AppText(R.string.server_enter_first)

    fun keep(host: String) = AppText(R.string.server_keep, host)
    fun forgot(host: String) = AppText(R.string.server_forgot, host)

    fun wrongChain(chainId: Long, mainnet: Boolean): String {
        val on = when (chainId) {
            1L -> AppText(R.string.server_mainnet)
            11_155_111L -> AppText(R.string.network_sepolia)
            17_000L -> "Holesky"
            else -> AppText(R.string.server_chain_id, chainId)
        }
        return if (mainnet) AppText(R.string.server_wrong_not_mainnet, on) else AppText(R.string.server_wrong_not_named, on, AppText(R.string.network_sepolia))
    }

    sealed interface Prep {
        data class Go(val url: String) : Prep

        data class AskPlain(val url: String) : Prep
        data class Bad(val message: String) : Prep

        object Offline : Prep
    }

    data class Result(val text: String, val danger: Boolean) {
        companion object {
            val OFFLINE: Result get() = Result(RpcServerSetup.OFFLINE, danger = false)
        }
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
        if (!online) return Prep.Offline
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
