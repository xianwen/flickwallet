package app.flickwallet.data.assembly

import app.flickwallet.core.CorePlan
import app.flickwallet.core.FlickCore
import app.flickwallet.core.Network
import app.flickwallet.core.Signed
import app.flickwallet.core.WalletSecret
import app.flickwallet.sync.provider.ProviderSession

class KeySigner<T : Any> private constructor(private val target: T, signed: Signed) {
    class Input<T : Any>(val target: T, val network: Network, val account: Int, val plan: CorePlan)

    private val id = signed.id
    private val bytes = signed.raw.copyOf()

    fun delivery(account: T): Signed {
        check(account === target)
        return Signed(id, bytes.copyOf())
    }

    companion object {
        @JvmSynthetic fun <T : Any> sign(secret: WalletSecret, command: ProviderSession.Signing<Input<T>>): KeySigner<T>? {
            val input = command.consume() ?: return null
            return KeySigner(input.target, FlickCore.sign(secret, input.network, input.account, input.plan))
        }
    }
}
