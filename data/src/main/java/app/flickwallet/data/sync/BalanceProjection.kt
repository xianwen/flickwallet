package app.flickwallet.data.sync

import java.math.BigInteger
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.Hex
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.store.WalletRepository

internal class BalanceProjection(private val clock: Clock, private val onUntimed: () -> Unit) {
    suspend fun project(batch: BatchVerification<AssetId>, repo: WalletRepository, suppressRise: Boolean) {
        val projection = batch.open(repo.walletId, repo, suppressRise) ?: return
        repo.projectBalance(projection, clock, onUntimed)
        batch.applied(repo.walletId)
    }

    suspend fun push(repo: WalletRepository, value: JsonValue, block: Long, suppressRise: Boolean): BatchVerification.Credit? {
        val bytes = runCatching { Hex.decode(value.string) }.getOrNull()
        if (bytes == null || bytes.size != 32) return null
        val batch = BatchVerification.push(AssetId.ETH, repo.walletId, BigInteger(1, bytes), block)
        project(batch, repo, suppressRise)
        return batch.finish()
    }
}
