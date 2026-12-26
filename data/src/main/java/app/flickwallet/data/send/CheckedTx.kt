package app.flickwallet.data.send

import app.flickwallet.core.ChainKind
import app.flickwallet.core.CoreFailure
import app.flickwallet.core.CorePlan
import app.flickwallet.core.FlickCore
import app.flickwallet.core.Network

import app.flickwallet.data.chain.tron.TronProviders
class CheckedTx private constructor(val hash: String, private val payload: Payload, val chain: ChainKind) {
    private class Payload(raw: ByteArray, val destination: TronProviders.Destination?) {
        val bytes = raw.copyOf()
    }

    private val bytes get() = payload.bytes
    internal val destination get() = payload.destination

    internal val raw: ByteArray get() = bytes.copyOf()

    internal val rawHex: String get() = bytes.joinToString("") { "%02x".format(it) }

    override fun toString() = "CheckedTx($hash)"

    companion object {
        internal fun verified(network: Network, plan: CorePlan, id: String, raw: ByteArray,
            destination: TronProviders.Destination? = null,
        ): CheckedTx {
            val copy = Payload(raw, destination)
            try {
                FlickCore.verify(network, plan, id, copy.bytes)
            } catch (_: IllegalArgumentException) {
                throw CoreFailure.SignedTxMismatch("row")
            }
            return CheckedTx(id, copy, plan.chain)
        }
    }
}
