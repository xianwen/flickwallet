package app.flickwallet.sync.history

import app.flickwallet.data.sync.ReadOrder
import app.flickwallet.proof.NativeCommit
import app.flickwallet.data.sync.Disposition

class HistoryPage<T : Any> private constructor(
    private val order: ReadOrder, private val target: T, val address: String, val key: String, val cursor: String?,
) {
    private var delivered = false

    @Synchronized fun <R : Any> received(rows: R, next: String?): HistoryDelta<T, R> {
        order.requireActive()
        check(!delivered)
        delivered = true
        return HistoryDelta.issue(this, rows, next)
    }

    internal fun requireTarget(repo: T, active: ReadOrder?, address: String) {
        check(repo === target && order === active && this.address == address)
        order.requireActive()
    }

    internal companion object {
        @JvmSynthetic internal fun <T : Any> open(order: ReadOrder, target: T, address: String, key: String, cursor: String?) =
            HistoryPage(order, target, address, key, cursor)
    }
}

class HistoryDelta<T : Any, R : Any> private constructor(
    val page: HistoryPage<T>, val rows: R, val next: String?,
) {
    private var reserved = false
    private var receipt: HistoryReceipt? = null

    @Synchronized fun reserve(repo: T, active: ReadOrder?, address: String) {
        page.requireTarget(repo, active, address)
        check(!reserved)
        reserved = true
    }

    @JvmSynthetic @Synchronized fun committed(record: NativeCommit) {
        check(reserved && receipt == null)
        receipt = HistoryReceipt.accept(this, record)
    }

    @Synchronized fun consume(repo: T, active: ReadOrder?, address: String, stored: String?, revision: Long) {
        page.requireTarget(repo, active, address)
        check(stored == page.cursor)
        checkNotNull(receipt).consume(revision)
    }

    internal companion object {
        @JvmSynthetic internal fun <T : Any, R : Any> issue(page: HistoryPage<T>, rows: R, next: String?) =
            HistoryDelta(page, rows, next)
    }
}

private class HistoryReceipt private constructor(private val revision: Long) {
    private var used = false
    fun consume(writer: Long) {
        check(!used && writer >= revision)
        used = true
    }
    companion object {
        fun accept(delta: HistoryDelta<*, *>, record: NativeCommit): HistoryReceipt {
            check(record.nonce === delta && record.disposition == Disposition.WRITTEN)
            return HistoryReceipt(record.revision)
        }
    }
}
