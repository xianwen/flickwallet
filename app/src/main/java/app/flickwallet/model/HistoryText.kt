package app.flickwallet.model

import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.history.HistoryBackfill

import app.flickwallet.data.history.HistoryFailure
object HistoryText {
    data class Lines(val title: String, val detail: String?, val fraction: Float?) {
        val nextTry: String? get() = detail?.takeIf { it.startsWith(NEXT_TRY) }
    }

    const val NEXT_TRY = "Next try"

    fun of(s: HistoryBackfill.State?, running: Boolean, nowMs: Long): Lines? {
        if (s == null || s.complete) return null
        val title = if (running) "Loading history now" else "Loading history"
        val waiting = s.retryAtMs?.takeIf { it > nowMs }
        val back = s.checkedBackToMs
        val block = s.checkedBackToBlock
        val detail = when {
            waiting != null -> "$NEXT_TRY ${HomeFormat.time(waiting, nowMs)}"
            back != null -> "Checked back to ${HomeFormat.day(back, nowMs)}"
            block != null -> "Checked back to block ${"%,d".format(block)}"
            else -> "Starting"
        }
        return Lines(title, detail, s.fraction)
    }

    fun footer(hasRows: Boolean, backfill: HistoryBackfill.State?, lines: Lines?, historyOn: Boolean): Boolean =
        hasRows && (lines != null || (backfill == null && historyOn))

    const val LOADING = "Loading history"
    const val EMPTY = "No activity yet."
    const val UNAVAILABLE = HistoryFailure.UNAVAILABLE
    const val TRY_AGAIN = "Try again"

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

