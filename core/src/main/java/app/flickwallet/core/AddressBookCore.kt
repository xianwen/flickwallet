package app.flickwallet.core

import app.flickwallet.core.rust.BookAddress as RBookAddress
import app.flickwallet.core.rust.BookMatch as RBookMatch
import app.flickwallet.core.rust.BookName as RBookName
import app.flickwallet.core.rust.ChainId as RChainId
import app.flickwallet.core.rust.Network as RNetwork
import app.flickwallet.core.rust.PaymentDirection as RDirection
import app.flickwallet.core.rust.PaymentEvidence as REvidence
import app.flickwallet.core.rust.PaymentKind as RKind
import app.flickwallet.core.rust.PaymentSigner as RSigner
import app.flickwallet.core.rust.PaymentStatus as RStatus
import app.flickwallet.core.rust.SaveDecision as RSaveDecision
import app.flickwallet.core.rust.bookCheckAddress as rBookCheckAddress
import app.flickwallet.core.rust.bookCheckName as rBookCheckName
import app.flickwallet.core.rust.bookCompatible as rBookCompatible
import app.flickwallet.core.rust.bookMatch as rBookMatch
import app.flickwallet.core.rust.bookPaymentStillProves as rBookPaymentStillProves
import app.flickwallet.core.rust.saveFromPayment as rSaveFromPayment

object AddressBookCore {
    sealed interface Address {
        data class Valid(val display: String, val identity: String) : Address
        data object Empty : Address
        data object BadChecksum : Address
        data class Invalid(val reason: String) : Address
    }

    sealed interface Name {
        data class Valid(val name: String) : Name
        data object Empty : Name
        data class TooLong(val max: Int) : Name
        data object HiddenCharacter : Name
    }

    sealed interface Match {
        data object New : Match
        data class Same(val index: Int) : Match
        data class LookAlike(val index: Int, val differing: List<Int>) : Match
    }

    enum class Direction { OUT, IN }
    enum class Status { SIGNED, PENDING, UNSEEN, CONFIRMED, FINAL, REJECTED, FAILED, SUPERSEDED, REPLACED, REORGED }
    enum class Signer { SIGNED_HERE, WALLET, OTHER, UNKNOWN }
    enum class Kind { TRANSFER, INTERNAL, DATA, PLACEHOLDER }

    data class Evidence(
        val chain: ChainKind,
        val network: Network,
        val direction: Direction,
        val status: Status,
        val amount: String,
        val signer: Signer,
        val kind: Kind,
        val destinations: List<String>,
        val ownAddresses: List<String>,
        val ownerResolved: Boolean = true,
    )

    enum class Refusal {
        RECEIVED, NOT_CONFIRMED, FAILED, REPLACED, REORGED, NOT_AUTHORIZED, SIGNER_UNKNOWN, INTERNAL,
        DATA_ONLY, PLACEHOLDER, NOT_POSITIVE, OWNER_UNRESOLVED, INVALID_DESTINATION, SELF_TRANSFER, SEVERAL_RECIPIENTS,
    }

    sealed interface Decision {
        data class Allowed(val display: String, val identity: String) : Decision
        data class Refused(val reason: Refusal) : Decision
    }

    fun checkAddress(chain: ChainKind, network: Network, input: String): Address =
        when (val r = rBookCheckAddress(chain.r, network.r, input)) {
            is RBookAddress.Valid -> Address.Valid(r.display, r.identity)
            is RBookAddress.Empty -> Address.Empty
            is RBookAddress.BadChecksum -> Address.BadChecksum
            is RBookAddress.Invalid -> Address.Invalid(r.reason)
        }

    fun checkName(input: String): Name = when (val r = rBookCheckName(input)) {
        is RBookName.Valid -> Name.Valid(r.name)
        is RBookName.Empty -> Name.Empty
        is RBookName.TooLong -> Name.TooLong(r.max.toInt())
        is RBookName.HiddenCharacter -> Name.HiddenCharacter
    }

    fun match(chain: ChainKind, candidate: String, saved: List<String>): Match =
        when (val r = rBookMatch(chain.r, candidate, saved)) {
            is RBookMatch.New -> Match.New
            is RBookMatch.Same -> Match.Same(r.index.toInt())
            is RBookMatch.LookAlike -> Match.LookAlike(r.index.toInt(), r.differing.map { it.toInt() })
        }

    fun compatible(entryChain: ChainKind, entryNetwork: Network, chain: ChainKind, network: Network): Boolean =
        rBookCompatible(entryChain.r, entryNetwork.r, chain.r, network.r)

    fun saveFromPayment(e: Evidence): Decision = when (val r = rSaveFromPayment(e.r)) {
        is RSaveDecision.Allowed -> Decision.Allowed(r.display, r.identity)
        is RSaveDecision.Refused -> Decision.Refused(Refusal.valueOf(r.reason.name))
    }

    fun stillProves(savedIdentity: String, e: Evidence?): Boolean = rBookPaymentStillProves(savedIdentity, e?.r)

    private val ChainKind.r: RChainId
        get() = when (this) {
            ChainKind.ETH -> RChainId.ETH
            ChainKind.BNB -> RChainId.BNB
            ChainKind.BTC -> RChainId.BTC
            ChainKind.TRON -> RChainId.TRON
            ChainKind.SOLANA -> RChainId.SOLANA
        }

    private val Network.r: RNetwork
        get() = when (this) {
            Network.MAINNET -> RNetwork.MAINNET
            Network.TESTNET -> RNetwork.TESTNET
        }

    private val Evidence.r: REvidence
        get() = REvidence(
            chain = chain.r,
            network = network.r,
            direction = RDirection.valueOf(direction.name),
            status = RStatus.valueOf(status.name),
            amount = amount,
            signer = RSigner.valueOf(signer.name),
            kind = RKind.valueOf(kind.name),
            destinations = destinations,
            ownAddresses = ownAddresses,
            ownerResolved = ownerResolved,
        )
}
