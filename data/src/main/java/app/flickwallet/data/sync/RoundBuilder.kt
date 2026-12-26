package app.flickwallet.data.sync

import java.util.Collections
import app.flickwallet.data.eth.EthReads
import app.flickwallet.data.rpc.RpcCall
import app.flickwallet.data.rpc.RpcResult

class Part(val kind: Kind, walletIds: Set<Long>, val from: Int, val size: Int) {
    val walletIds: Set<Long> = Collections.unmodifiableSet(LinkedHashSet(walletIds))
    enum class Kind { BALANCES, ETH_ONLY, PENDING, LOGS, FINALIZED, BLOCK_TIMES }

    fun of(results: List<RpcResult>): List<RpcResult> = results.subList(from, from + size)
}

class Round(calls: List<RpcCall>, parts: List<Part>) {
    val calls: List<RpcCall> = Collections.unmodifiableList(ArrayList(calls))
    val parts: List<Part> = Collections.unmodifiableList(ArrayList(parts))
    fun part(kind: Part.Kind): Part? = parts.firstOrNull { it.kind == kind }

    fun parts(kind: Part.Kind): List<Part> = parts.filter { it.kind == kind }
}

class RoundBuilder {
    private val calls = ArrayList<RpcCall>()
    private val parts = ArrayList<Part>()

    fun part(kind: Part.Kind, walletIds: Set<Long>, more: List<RpcCall>): Part? {
        if (more.isEmpty()) return null
        return Part(kind, walletIds, calls.size, more.size).also {
            parts += it
            calls += more
        }
    }

    fun balances(reads: EthReads, wallets: List<SyncWallet>, withBlockNumber: Boolean, blockTag: String = "latest") {
        wallets.chunked(BALANCE_GROUP).forEach { g ->
            part(Part.Kind.BALANCES, g.map { it.id }.toSet(), listOf(reads.readAllCall(g.map { it.address }, withBlockNumber, blockTag)))
        }
    }

    val size: Int get() = calls.size

    fun build() = Round(calls.toList(), parts.toList())

    companion object {
        const val BALANCE_GROUP = 10
    }
}
