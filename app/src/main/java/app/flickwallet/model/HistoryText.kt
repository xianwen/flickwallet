package app.flickwallet.model

import app.flickwallet.R
import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.history.HistoryBackfill

object HistoryText {
    data class Lines(val title: String, val detail: String?, val fraction: Float?, val nextTry: String? = null)

    fun of(s: HistoryBackfill.State?, running: Boolean, nowMs: Long): Lines? {
        if (s == null || s.complete) return null
        val title = if (running) AppText(R.string.history_loading_now) else LOADING
        val waiting = s.retryAtMs?.takeIf { it > nowMs }
        val back = s.checkedBackToMs
        val block = s.checkedBackToBlock
        val nextTry = waiting?.let { AppText(R.string.history_next_try, HomeFormat.time(it, nowMs, words = AppFormatWords.current)) }
        val detail = when {
            nextTry != null -> nextTry
            back != null -> AppText(R.string.history_checked_back, HomeFormat.day(back, nowMs, words = AppFormatWords.current))
            block != null -> AppText(R.string.history_checked_block, "%,d".format(block))
            else -> AppText(R.string.history_starting)
        }
        return Lines(title, detail, s.fraction, nextTry)
    }

    fun footer(hasRows: Boolean, backfill: HistoryBackfill.State?, lines: Lines?, historyOn: Boolean): Boolean =
        hasRows && (lines != null || (backfill == null && historyOn))

    val LOADING: String get() = AppText(R.string.history_loading)
    val EMPTY: String get() = AppText(R.string.history_empty)
    val LIMITED: String get() = AppText(R.string.bnb_partial)

    fun mixedSlot(hasRows: Boolean?, chains: List<ChainVerdict>?): Slot =
        slot(hasRows, chains?.filterNot { it.chain == app.flickwallet.core.ChainKind.BNB })
    val UNAVAILABLE: String get() = AppText(R.string.history_unavailable)
    val TRY_AGAIN: String get() = AppText(R.string.action_try_again)

    enum class Slot { NONE, BLANK, LOADING, EMPTY, UNAVAILABLE }

    fun slot(hasRows: Boolean?, chains: List<ChainVerdict>?): Slot = when {
        hasRows == true -> Slot.NONE
        hasRows == null || chains == null -> Slot.BLANK
        chains.any { it.history == HistoryRead.LOADING } -> Slot.LOADING
        chains.any { it.history == HistoryRead.FAILED } -> Slot.UNAVAILABLE
        else -> Slot.EMPTY
    }

    data class Recent(val slot: Slot, val spoken: String)

    fun recent(slot: Slot, spinner: Boolean): Recent = when {
        slot == Slot.NONE || slot == Slot.BLANK -> Recent(slot, "")
        spinner -> Recent(Slot.LOADING, LOADING)
        slot == Slot.LOADING -> Recent(Slot.BLANK, "")
        slot == Slot.EMPTY -> Recent(slot, EMPTY)
        else -> Recent(slot, UNAVAILABLE)
    }
}

class HistorySpinnerMemory {
    val pendingSince = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    val shownAt = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    val lastAnnounced = java.util.concurrent.ConcurrentHashMap<Long, String>()

    @Volatile var now: () -> Long = System::currentTimeMillis

    companion object {
        const val DELAY_MS = 300L
        const val HOLD_MS = 500L
        const val LIVE_MS = 1_000L
    }
}

