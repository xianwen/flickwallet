package app.flickwallet.data.btc

import java.math.BigInteger
import app.flickwallet.core.BtcPlan
import app.flickwallet.core.BtcUtxo
import app.flickwallet.core.ChainKind
import app.flickwallet.core.CorePlan
import app.flickwallet.core.FlickCore
import app.flickwallet.core.Network
import app.flickwallet.core.Signed
import app.flickwallet.core.WalletSecret
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.rpc.BroadcastResult
import app.flickwallet.data.send.CheckedTx
import app.flickwallet.data.send.PlanResult
import app.flickwallet.data.send.SendAdapter
import app.flickwallet.data.send.SendPlan
import app.flickwallet.data.send.SendRefusal
import app.flickwallet.data.send.Validity
import app.flickwallet.data.store.WalletEntry

data class BtcSendPlan(
    override val walletId: Long,
    override val accountIndex: Int,
    override val from: String,
    override val network: Network,
    val accountXpub: String,
    val coins: List<BtcUtxo>,
    override val to: String,
    val amountSat: Long,
    val feeSat: Long,
    val changeSat: Long,
    val changeIndex: Int,
    val vbytes: Long,
) : SendPlan {
    override val chain get() = ChainKind.BTC
    override val asset get() = AssetId.BTC
    override val amount: BigInteger get() = BigInteger.valueOf(amountSat)
    override val fee: BigInteger get() = BigInteger.valueOf(feeSat)
    override val validity get() = Validity.Open
    override val replaces: String? get() = null

    override fun core() = CorePlan.Btc(accountXpub, coins, to, amountSat, feeSat, changeSat, changeIndex)

    val plan: BtcPlan get() = BtcPlan(amountSat, feeSat, changeSat, vbytes, coins)

    companion object {
        fun plan(entry: WalletEntry, network: Network, spendable: BtcSpendable, to: String, amountSat: Long?, rateSatVb: Long): PlanResult<BtcSendPlan> {
            val xpub = entry.btcXpub ?: return PlanResult.Refused(SendRefusal.NoBitcoinKey)
            val utxos = spendable.coins.map { BtcUtxo(it.txid, it.vout, it.valueSat, it.change, it.index) }
            return try {
                val p = FlickCore.btcPlan(network, utxos, to, amountSat, rateSatVb)
                PlanResult.Ok(
                    BtcSendPlan(
                        walletId = entry.id, accountIndex = entry.accountIndex ?: 0, from = entry.btcAddress ?: "", network = network,
                        accountXpub = xpub, coins = p.coins, to = to, amountSat = p.amountSat, feeSat = p.feeSat, changeSat = p.changeSat,
                        changeIndex = spendable.changeIndex, vbytes = p.vbytes,
                    ),
                )
            } catch (e: Exception) {
                PlanResult.Refused(e.message ?: "refused", e)
            }
        }
    }
}

internal object BtcPlanText {
    fun encode(p: BtcSendPlan): String =
        listOf("1", p.accountXpub, p.to, p.amountSat, p.feeSat, p.changeSat, p.changeIndex, p.vbytes, p.coins.joinToString(",") { "${it.txid}:${it.vout}:${it.valueSat}:${it.change}:${it.index}" })
            .joinToString("|")

    fun decode(text: String, entry: WalletEntry, network: Network): BtcSendPlan? = runCatching {
        val f = text.split("|")
        if (f.size != 9 || f[0] != "1") return null
        val coins = f[8].split(",").map { c ->
            val p = c.split(":")
            require(p.size == 5)
            BtcUtxo(p[0], p[1].toInt(), p[2].toLong(), p[3].toInt(), p[4].toInt())
        }
        BtcSendPlan(
            walletId = entry.id, accountIndex = entry.accountIndex ?: 0, from = entry.btcAddress ?: "", network = network,
            accountXpub = f[1], coins = coins, to = f[2], amountSat = f[3].toLong(), feeSat = f[4].toLong(), changeSat = f[5].toLong(),
            changeIndex = f[6].toInt(), vbytes = f[7].toLong(),
        )
    }.getOrNull()
}

class BtcSendAdapter(private val btc: BtcSync, private val entry: WalletEntry) : SendAdapter<BtcSendPlan> {
    override val chain get() = ChainKind.BTC

    override suspend fun signAndStore(secret: WalletSecret, plan: BtcSendPlan, nowMs: Long): Signed {
        require(plan.walletId == entry.id && plan.accountXpub == entry.btcXpub) { "the plan is for another wallet" }
        val signed = FlickCore.sign(secret, plan.network, plan.accountIndex, plan.core())
        btc.storeSigned(entry, plan, signed)
        return signed
    }

    override suspend fun verify(id: String, signed: Signed?, nowMs: Long): CheckedTx? = btc.checked(entry, id, signed)

    override suspend fun broadcast(tx: CheckedTx, plan: BtcSendPlan?, nowMs: Long): BroadcastResult = btc.broadcast(entry, tx)
}
