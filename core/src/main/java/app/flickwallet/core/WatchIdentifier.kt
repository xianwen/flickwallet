package app.flickwallet.core

import app.flickwallet.core.rust.ChainId as RChainId
import app.flickwallet.core.rust.Network as RNetwork
import app.flickwallet.core.rust.WatchKind as RWatchKind
import app.flickwallet.core.rust.WatchParse as RWatchParse
import app.flickwallet.core.rust.WatchRefusal as RWatchRefusal
import app.flickwallet.core.rust.parseWatch as rParseWatch

object WatchIdentifier {
    enum class Kind {
        ADDRESS,

        ACCOUNT_KEY,
    }

    enum class Refusal { SECRET, WRONG_NETWORK, UNSUPPORTED_KEY, UNKNOWN }

    sealed interface Parse {
        data class Target(val chain: ChainKind, val kind: Kind, val value: String) : Parse

        data class Refused(val reason: Refusal) : Parse
    }

    fun parse(network: Network, text: String): Parse =
        when (val r = rParseWatch(if (network == Network.MAINNET) RNetwork.MAINNET else RNetwork.TESTNET, text)) {
            is RWatchParse.Target -> if (r.chain == RChainId.BNB) Parse.Refused(Refusal.UNKNOWN) else Parse.Target(
                chain = when (r.chain) {
                    RChainId.ETH -> ChainKind.ETH
                    RChainId.BTC -> ChainKind.BTC
                    RChainId.TRON -> ChainKind.TRON
                    RChainId.SOLANA -> ChainKind.SOLANA
                    RChainId.BNB -> error("unreachable: BNB is refused above")
                },
                kind = when (r.kind) {
                    RWatchKind.ADDRESS -> Kind.ADDRESS
                    RWatchKind.ACCOUNT_KEY -> Kind.ACCOUNT_KEY
                },
                value = r.value,
            )
            is RWatchParse.Refused -> Parse.Refused(
                when (r.reason) {
                    RWatchRefusal.SECRET -> Refusal.SECRET
                    RWatchRefusal.WRONG_NETWORK -> Refusal.WRONG_NETWORK
                    RWatchRefusal.UNSUPPORTED_KEY -> Refusal.UNSUPPORTED_KEY
                    RWatchRefusal.UNKNOWN -> Refusal.UNKNOWN
                },
            )
        }
}
