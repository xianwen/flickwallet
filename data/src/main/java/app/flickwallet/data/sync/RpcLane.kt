package app.flickwallet.data.sync

import app.flickwallet.sync.history.BatchHistory
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.rpc.BroadcastResult
import app.flickwallet.data.rpc.EndpointPool
import app.flickwallet.data.rpc.EndpointState
import app.flickwallet.data.rpc.RpcCall
import app.flickwallet.data.rpc.RpcResult
import app.flickwallet.data.rpc.valueOrThrow
import app.flickwallet.data.send.CheckedTx

import app.flickwallet.data.eth.EthReads
import app.flickwallet.data.eth.SourceCatalog
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.EndpointConfig
interface RpcLane {
    suspend fun batch(calls: List<RpcCall>): List<RpcResult>

    suspend fun call(call: RpcCall): JsonValue = batch(listOf(call)).single().valueOrThrow()

    suspend fun broadcast(tx: CheckedTx): BroadcastResult

    suspend fun batchEach(calls: List<RpcCall>): List<List<RpcResult>?>

    suspend fun broadcastAnswers(tx: CheckedTx): List<RpcResult?>?

    fun configuredCount(): Int
}

class BackfillLane internal constructor(private val pool: EndpointPool) {
    internal val archive get() = pool.routes.archive
    internal suspend fun read(state: EndpointState, calls: List<RpcCall>, reserve: Double) =
        pool.routes.pinned(state, calls, reserve)
    internal suspend fun call(call: RpcCall) = pool.call(call)
}

internal sealed interface FinalityRpc {
    suspend fun <T : Any> confirm(call: RpcCall, decode: (String, Result<RpcResult>) -> T?): T?
}

internal class RegisteredRpc(private val pool: EndpointPool) : FinalityRpc {
    private val routes = pool.routes
    val history = BackfillLane(pool)
    val budget get() = routes.ranked().firstOrNull()?.bucket
    val ranked get() = routes.ranked()
    val endpoints get() = pool.states
    fun allDown() = pool.allDown()
    fun nextTryAtMs() = routes.nextTry()
    fun replaceEndpoints(list: List<EndpointConfig>) = pool.replaceEndpoints(list)
    suspend fun checkChains(id: Long) = pool.checkChains(id)
    suspend fun probe() = routes.probe(listOf(RpcCall("eth_blockNumber")))
    fun noteHead(id: String, head: Long) = pool.noteHead(id, head)
    fun onNetworkBack() = pool.onNetworkBack()

    val direct: RpcLane = object : RpcLane {
        override suspend fun batch(calls: List<RpcCall>) = routes.read(calls).second
        override suspend fun broadcast(tx: CheckedTx) = pool.broadcast(tx)
        override suspend fun batchEach(calls: List<RpcCall>) = routes.quorum(calls)
        override suspend fun broadcastAnswers(tx: CheckedTx) = pool.broadcastAnswers(tx)
        override fun configuredCount() = routes.configured()
    }

    private val serial = object : RpcLane by direct {
        override suspend fun batch(calls: List<RpcCall>) = routes.pinned(routes.primary(), calls, 0.0)
        override suspend fun call(call: RpcCall) = batch(listOf(call)).single().valueOrThrow()
    }

    fun followUp(interactive: Boolean): RpcLane = if (interactive) direct else serial

    fun scheduled(mailbox: BatchMailbox): RpcLane = object : RpcLane {
        override suspend fun batch(calls: List<RpcCall>) =
            mailbox.immediate(calls.size) { direct.batch(calls) }

        override suspend fun broadcast(tx: CheckedTx) = mailbox.delivery(tx.hash) { direct.broadcast(tx) }

        override suspend fun batchEach(calls: List<RpcCall>) =
            mailbox.immediate(calls.size * configuredCount()) { direct.batchEach(calls) }

        override suspend fun broadcastAnswers(tx: CheckedTx) = mailbox.delivery(tx.hash) { direct.broadcastAnswers(tx) }
        override fun configuredCount() = direct.configuredCount()
    }

    private fun target(peer: EndpointState) = LogTarget(peer.config.logsRange.coerceAtLeast(1)) { calls ->
        routes.pinned(peer, calls, 0.0)
    }

    val logs = LogLane { target(routes.primary()) }

    override suspend fun <T : Any> confirm(call: RpcCall, decode: (String, Result<RpcResult>) -> T?) = routes.confirm(call, decode)

    class Plan(val round: Round, pending: List<Pair<PendingPlan, Part?>>, val window: BatchHistory.Window?,
        members: List<SyncWallet>, val withBlock: Boolean, val known: Long?,
    ) {
        val members: List<SyncWallet> = java.util.Collections.unmodifiableList(ArrayList(members))
        val pending: List<Pair<PendingPlan, Part?>> = java.util.Collections.unmodifiableList(ArrayList(pending))
    }

    class Answer private constructor(
        val source: String, val plan: Plan, replies: List<RpcResult>, val target: LogTarget?,
    ) {
        val version = SourceCatalog.VERSION
        val results: List<RpcResult> = java.util.Collections.unmodifiableList(ArrayList(replies))

        private var decoded = false
        @Synchronized fun balances(reads: EthReads): BatchVerification<AssetId>? {
            check(!decoded)
            decoded = true
            return BalanceRound.decode(reads, plan.members, plan.round, results, plan.withBlock, plan.known)
        }

        internal companion object {
            suspend fun fetch(owner: RegisteredRpc, withRange: Boolean, background: Boolean, build: (Long?) -> Plan): Answer {
                val (peer, plan, replies) = owner.routes.round(withRange, background,
                    { state -> build(state?.config?.logsRange?.coerceAtLeast(1)) }, { it.round.calls })
                return Answer(peer.config.id, plan, replies, plan.window?.let { owner.target(peer) })
            }
        }
    }

    suspend fun round(withRange: Boolean, background: Boolean, build: (Long?) -> Plan) =
        Answer.fetch(this, withRange, background, build)
}
