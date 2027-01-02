package app.flickwallet.model

import java.math.BigDecimal
import java.net.URLDecoder
import app.flickwallet.core.Network
import app.flickwallet.core.ChainKind
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.EthNetwork
import app.flickwallet.data.model.SolanaNetwork

sealed interface Scan {
    data class Target(val kind: AddressKind, val address: String, val asset: AssetId?, val amount: String?, val evmChain: ChainKind? = null) : Scan

    data class Refused(val reason: ScanRefusal, val kind: AddressKind? = null, val asset: AssetId? = null) : Scan
}

enum class ScanRefusal {
    NOT_ADDRESS,

    WRONG_CHAIN,

    WRONG_ASSET,

    OTHER_NETWORK,

    UNKNOWN_TOKEN,

    BAD_AMOUNT,

    UNSUPPORTED,
}

object ScanPayload {
    private val SCHEMES = mapOf(
        "bitcoin" to AddressKind.BITCOIN,
        "ethereum" to AddressKind.ETHEREUM,
        "solana" to AddressKind.SOLANA,
        "tron" to AddressKind.TRON,
    )
    private val SCHEME = Regex("[A-Za-z][A-Za-z0-9+.-]*")

    private val DECIMAL = Regex("[0-9]+(\\.[0-9]+)?")

    private val EIP681_NUMBER = Regex("[0-9]+(\\.[0-9]+)?([eE][0-9]{1,2})?")

    fun read(text: String, network: Network, expect: AssetId? = null): Scan {
        val t = text.trim()
        val scheme = t.substringBefore(':', "").takeIf { it.matches(SCHEME) }
            ?: return target(null, t, null, null, network, expect)
        val kind = SCHEMES[scheme.lowercase()] ?: return refuse(ScanRefusal.UNSUPPORTED)
        val rest = t.substring(scheme.length + 1)
        val path = rest.substringBefore('?')
        val q = params(rest.substringAfter('?', "")) ?: return refuse(ScanRefusal.UNSUPPORTED)
        return when (kind) {
            AddressKind.BITCOIN -> bitcoin(path, q, network, expect)
            AddressKind.BNB, AddressKind.ETHEREUM -> ethereum(path, q, network, expect)
            AddressKind.SOLANA -> solana(path, q, network, expect)
            AddressKind.TRON -> if ("amount" in q) refuse(ScanRefusal.UNSUPPORTED) else target(kind, path, null, null, network, expect)
        }
    }

    private fun bitcoin(path: String, q: Map<String, String>, network: Network, expect: AssetId?): Scan {
        if (path.isEmpty() || q.keys.any { it.startsWith("req-") }) return refuse(ScanRefusal.UNSUPPORTED)
        val address = if (path == path.uppercase() && BECH32_HRPS.any { path.startsWith(it) }) path.lowercase() else path
        val amount = q["amount"]?.let { decimal(it, AssetId.BTC.decimals) ?: return refuse(ScanRefusal.BAD_AMOUNT) }
        return target(AddressKind.BITCOIN, address, amount?.let { AssetId.BTC }, amount, network, expect)
    }

    private val BECH32_HRPS = listOf("BC1", "TB1", "BCRT1")

    private fun ethereum(path: String, q: Map<String, String>, network: Network, expect: AssetId?): Scan {
        val head = path.removePrefix("pay-").substringBefore('/')
        val function = path.substringAfter('/', "").takeIf { '/' in path }
        val target = head.substringBefore('@')
        val chain = head.substringAfter('@', "").takeIf { '@' in head }
        val bnb = chain == "56" && network == Network.MAINNET
        val kind = if (bnb) AddressKind.BNB else AddressKind.ETHEREUM
        val net: app.flickwallet.data.model.EvmNetwork = if (bnb) app.flickwallet.data.model.BnbNetwork else EthNetwork.of(network)
        if (expect != null && expect.chain != kind.chain) return Scan.Refused(ScanRefusal.WRONG_CHAIN, kind = kind)
        if (chain != null && chain.toLongOrNull() != net.chainId) {
            return refuse(if (chain.all(Char::isDigit) && chain.isNotEmpty()) ScanRefusal.OTHER_NETWORK else ScanRefusal.UNSUPPORTED)
        }
        if ("amount" in q) return refuse(ScanRefusal.UNSUPPORTED)
        return when (function) {
            null -> {
                val amount = q["value"]?.let { baseUnits(it, net.native.decimals) ?: return refuse(ScanRefusal.BAD_AMOUNT) }
                target(kind, target, amount?.let { net.native }, amount, network, expect)
            }
            "transfer" -> {
                val token = AssetId.entries.firstOrNull { net.tokenContract(it).equals(target, ignoreCase = true) }
                    ?: return refuse(ScanRefusal.UNKNOWN_TOKEN)
                val to = q["address"] ?: return refuse(ScanRefusal.NOT_ADDRESS)
                val amount = q["uint256"]?.let { baseUnits(it, token.decimals) ?: return refuse(ScanRefusal.BAD_AMOUNT) }
                target(kind, to, token, amount, network, expect)
            }
            else -> refuse(ScanRefusal.UNSUPPORTED)
        }
    }

    private fun solana(path: String, q: Map<String, String>, network: Network, expect: AssetId?): Scan {
        if (path.startsWith("http", ignoreCase = true)) return refuse(ScanRefusal.UNSUPPORTED)
        val mints = (if (network == Network.MAINNET) SolanaNetwork.MAINNET else SolanaNetwork.DEVNET).mints
        val token = q["spl-token"]?.let { m -> mints.entries.firstOrNull { it.value == m }?.key ?: return refuse(ScanRefusal.UNKNOWN_TOKEN) }
        val amount = q["amount"]?.let { decimal(it, (token ?: AssetId.SOL).decimals) ?: return refuse(ScanRefusal.BAD_AMOUNT) }
        return target(AddressKind.SOLANA, path, token ?: amount?.let { AssetId.SOL }, amount, network, expect)
    }

    private fun target(kind: AddressKind?, text: String, asset: AssetId?, amount: String?, network: Network, expect: AssetId?): Scan {
        val c = SendPick.classify(text, network)
        if (':' in text || c !is AddressClass.Valid || (kind != null && c.kind != kind && !(kind == AddressKind.BNB && c.kind == AddressKind.ETHEREUM))) return refuse(ScanRefusal.NOT_ADDRESS)
        val selected = kind ?: if (expect?.chain == AddressKind.BNB.chain && c.kind == AddressKind.ETHEREUM && network == Network.MAINNET) AddressKind.BNB else c.kind
        if (expect != null && expect.chain != selected.chain) return Scan.Refused(ScanRefusal.WRONG_CHAIN, kind = c.kind)
        if (expect != null && asset != null && asset != expect) return Scan.Refused(ScanRefusal.WRONG_ASSET, asset = asset)
        val route = kind?.chain?.takeIf { network == Network.MAINNET && (it == ChainKind.ETH || it == ChainKind.BNB) }
        return Scan.Target(selected, c.normalized, asset, amount, route)
    }

    private fun refuse(reason: ScanRefusal) = Scan.Refused(reason)

    private val READ = setOf("amount", "value", "address", "uint256", "spl-token")

    private fun params(query: String): Map<String, String>? {
        val out = HashMap<String, String>()
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val k = decode(part.substringBefore('='))?.lowercase() ?: return null
            val v = decode(part.substringAfter('=', "")) ?: return null
            if (k in out) { if (k in READ) return null } else out[k] = v
        }
        return out
    }

    private fun decode(s: String): String? = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrNull()

    private fun decimal(s: String, decimals: Int): String? {
        if (!s.matches(DECIMAL)) return null
        val d = BigDecimal(s).stripTrailingZeros()
        return d.takeIf { it.signum() > 0 && it.scale() <= decimals }?.toPlainString()
    }

    private fun baseUnits(s: String, decimals: Int): String? {
        if (!s.matches(EIP681_NUMBER)) return null
        val units = BigDecimal(s).stripTrailingZeros()
        if (units.signum() <= 0 || units.scale() > 0) return null
        return units.movePointLeft(decimals).stripTrailingZeros().toPlainString()
    }
}
