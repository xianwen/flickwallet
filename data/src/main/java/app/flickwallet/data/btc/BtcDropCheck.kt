package app.flickwallet.data.btc

import app.flickwallet.data.store.WalletRepository
import kotlinx.coroutines.CancellationException

object BtcDropCheck {
    enum class Answer {
        NOT_FOUND,
        FOUND,

        UNSURE,

        NO_ANSWER,
    }

    data class Marks(val public: Set<String> = emptySet(), val lastResort: Set<String> = emptySet()) {
        fun only(pending: Set<String>) = Marks(public.intersect(pending), lastResort.intersect(pending))

        operator fun plus(o: Marks) = Marks(public + o.public, lastResort + o.lastResort)

        fun encode(): String = (public.sorted().map { "p:$it" } + lastResort.sorted().map { "l:$it" }).joinToString(" ")

        val isEmpty: Boolean get() = public.isEmpty() && lastResort.isEmpty()

        companion object {
            fun decode(text: String?): Marks {
                val tokens = text?.split(' ').orEmpty()
                return Marks(
                    tokens.filter { it.startsWith("p:") }.map { it.drop(2) }.toSet(),
                    tokens.filter { it.startsWith("l:") }.map { it.drop(2) }.toSet(),
                )
            }
        }
    }

    interface Rows {
        suspend fun pending(): List<String>
        suspend fun marks(): Marks
        suspend fun mark(marks: Marks)
    }

    const val META_LISTED = WalletRepository.META_BTC_PENDING_LISTED_BY

    class RepoRows(private val repo: WalletRepository) : Rows {
        override suspend fun pending() = repo.btcPendingUnsigned()
        override suspend fun marks() = Marks.decode(repo.meta(META_LISTED))
        override suspend fun mark(marks: Marks) {
            if (marks.isEmpty) repo.deleteMeta(META_LISTED) else repo.putMeta(META_LISTED, marks.encode())
        }
    }

    suspend fun gone(indexer: BtcIndexer, rows: Rows, listed: Set<String>): List<String> {
        val pending = rows.pending().distinct()
        val failover = failoverOf(indexer)
        val stored = rows.marks()
        val seen = Marks(
            pending.filter { failover?.listedByPublic(it) == true }.toSet(),
            pending.filter { failover?.listedByLastResort(it) == true }.toSet(),
        )
        val marks = (stored + seen).only(pending.toSet())
        if (marks != stored) rows.mark(marks)
        return pending.filter { it !in listed }.filter { leftTheNetwork(indexer, it, marks) }
    }

    suspend fun leftTheNetwork(indexer: BtcIndexer, txid: String, marks: Marks): Boolean = when (indexer) {
        is BtcRouter -> {
            val own = indexer.ownIndexer
            val fallback = indexer.fallback
            if (own == null) {
                leftTheNetwork(indexer.publicIndexer, txid, marks)
            } else {
                val publicMayAnswer = fallback == OwnServerFallback.PUBLIC_ON_FAILURE
                when (answer(own, txid)) {
                    Answer.NOT_FOUND -> !(publicMayAnswer && txid in marks.public) || leftTheNetwork(indexer.publicIndexer, txid, marks)
                    Answer.NO_ANSWER -> publicMayAnswer && leftTheNetwork(indexer.publicIndexer, txid, marks)
                    else -> false
                }
            }
        }
        is FailoverIndexer -> when {
            txid !in marks.lastResort || indexer.lastResorts.isEmpty() -> allNotFound(indexer.primaries, txid)
            !indexer.lastResortAsks.mayAsk(txid) -> false
            else -> allNotFound(indexer.primaries, txid) && lastResortsAgree(indexer, txid)
        }
        else -> allNotFound(indexer.members, txid)
    }

    private fun failoverOf(indexer: BtcIndexer): FailoverIndexer? =
        indexer as? FailoverIndexer ?: (indexer as? BtcRouter)?.publicIndexer as? FailoverIndexer

    private suspend fun lastResortsAgree(indexer: FailoverIndexer, txid: String): Boolean {
        for (s in indexer.lastResorts) {
            if (answer(s, txid) != Answer.NOT_FOUND) {
                indexer.lastResortAsks.answered(txid)
                return false
            }
        }
        return true
    }

    private suspend fun allNotFound(servers: List<BtcIndexer>, txid: String): Boolean {
        if (servers.isEmpty()) return false
        for (s in servers) if (answer(s, txid) != Answer.NOT_FOUND) return false
        return true
    }

    suspend fun answer(server: BtcIndexer, txid: String): Answer = try {
        when (server.txState(txid)) {
            BtcTxState.UNKNOWN -> Answer.NOT_FOUND
            null -> Answer.UNSURE
            else -> Answer.FOUND
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (BtcRouter.fallsBack(e)) Answer.NO_ANSWER else Answer.UNSURE
    }
}
