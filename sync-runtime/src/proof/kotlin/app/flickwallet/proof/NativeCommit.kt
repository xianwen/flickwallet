package app.flickwallet.proof

import app.flickwallet.data.sync.Disposition

interface NativeCommit {
    val nonce: Any
    val disposition: Disposition
    val predecessor: Long?
    val revision: Long
}
