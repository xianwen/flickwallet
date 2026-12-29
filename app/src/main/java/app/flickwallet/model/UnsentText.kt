package app.flickwallet.model

import app.flickwallet.R
import app.flickwallet.data.format.Money
import app.flickwallet.data.format.Unsent
import app.flickwallet.data.store.TxRow
import app.flickwallet.ui.Dir
import app.flickwallet.ui.StepState

object UnsentText {
    val DIDNT: String get() = AppText(R.string.notmoved_title_didnt)
    val REPLACED: String get() = AppText(R.string.notmoved_title_replaced)
    val SPEED_UP_DROPPED: String get() = AppText(R.string.notmoved_title_speedup_dropped)

    enum class Title {
        DIDNT, REPLACED, SPEED_UP_DROPPED;

        val text: String get() = when (this) {
            DIDNT -> UnsentText.DIDNT
            REPLACED -> UnsentText.REPLACED
            SPEED_UP_DROPPED -> UnsentText.SPEED_UP_DROPPED
        }
    }

    enum class Action(@androidx.annotation.StringRes private val words: Int) {
        SEND_AGAIN(R.string.detail_send_again),
        VIEW_ACTIVITY(R.string.notmoved_view_activity),
        VIEW_OTHER(R.string.notmoved_view_other),
        VIEW_ORIGINAL(R.string.notmoved_view_original),
        VIEW_EARLIER(R.string.notmoved_view_earlier),
        VIEW_NEWER(R.string.notmoved_view_newer),
        ;

        val label: String get() = AppText(words)
    }

    data class Ui(
        val title: String,
        val explanation: String,
        val lastStep: String,
        val marker: StepState,
        val stepAtMs: Long,
        val sentAction: Action,
        val detailActions: List<Action>,
        val link: TxRow?,
        val rowVerb: String,
        val rowStatus: String,
        val dir: Dir,
        val didnt: Boolean = false,
    ) {
        fun spokenAmount(amount: String): String = if (didnt) AppText(R.string.notmoved_spoken_didnt, amount) else amount
    }

    fun of(row: TxRow, state: Unsent.State, speedUp: Boolean = state.samePayment, sendAgainAllowed: Boolean = true): Ui {
        val amount = Money.reviewWithUnit(row.amount, row.asset)
        val link = state.link
        fun ui(
            title: Title, explanation: String, lastStep: String, marker: StepState, sent: Action, detail: List<Action>,
            rowVerb: String, rowStatus: String,
        ): Ui {
            val didnt = title == Title.DIDNT
            val linked = { a: Action -> if (a == Action.SEND_AGAIN) sendAgainAllowed else a == Action.VIEW_ACTIVITY || link != null }
            return Ui(
                title.text, explanation, lastStep, marker, state.stepAtMs,
                if (linked(sent)) sent else Action.VIEW_ACTIVITY, detail.filter(linked), link, rowVerb, rowStatus,
                if (marker == StepState.ENDED) Dir.ENDED else Dir.FAILED,
                didnt = didnt,
            )
        }
        return when (state.kind) {
            Unsent.Kind.DROPPED -> ui(
                Title.DIDNT, AppText(R.string.notmoved_dropped), AppText(R.string.notmoved_step_dropped), StepState.FAILED,
                Action.SEND_AGAIN, listOf(Action.SEND_AGAIN), DIDNT, AppText(R.string.notmoved_step_dropped),
            )
            Unsent.Kind.DROPPED_EARLIER_WAITING -> if (speedUp) ui(
                Title.SPEED_UP_DROPPED, AppText(R.string.notmoved_original_waiting), AppText(R.string.notmoved_step_dropped), StepState.ENDED,
                Action.VIEW_ORIGINAL, listOf(Action.VIEW_ORIGINAL), DIDNT, AppText(R.string.notmoved_step_dropped),
            ) else ui(
                Title.DIDNT, AppText(R.string.notmoved_dropped_earlier), AppText(R.string.notmoved_step_dropped), StepState.FAILED,
                Action.VIEW_EARLIER, listOf(Action.VIEW_EARLIER), DIDNT, AppText(R.string.notmoved_step_dropped),
            )
            Unsent.Kind.REPLACED_OTHER -> ui(
                Title.DIDNT, AppText(R.string.notmoved_other_tx, amount),
                AppText(R.string.notmoved_step_other_tx), StepState.FAILED, Action.VIEW_ACTIVITY, emptyList(),
                DIDNT, AppText(R.string.notmoved_row_other_tx),
            )
            Unsent.Kind.OWN_SAME_PAYMENT -> ui(
                Title.REPLACED, AppText(R.string.notmoved_own_same), AppText(R.string.notmoved_step_other_confirmed), StepState.ENDED,
                Action.VIEW_OTHER, listOf(Action.VIEW_OTHER), REPLACED, AppText(R.string.notmoved_row_own_same),
            )
            Unsent.Kind.OWN_DIFFERENT_PAYMENT -> ui(
                Title.DIDNT, AppText(R.string.notmoved_own_different, amount), AppText(R.string.notmoved_step_other_confirmed), StepState.FAILED,
                Action.SEND_AGAIN, listOf(Action.VIEW_OTHER, Action.SEND_AGAIN), DIDNT, AppText(R.string.notmoved_row_own_different),
            )
            Unsent.Kind.OWN_FAILED -> ui(
                Title.DIDNT, AppText(R.string.notmoved_own_failed), AppText(R.string.notmoved_step_other_failed), StepState.FAILED,
                Action.VIEW_OTHER, listOf(Action.VIEW_OTHER), DIDNT, AppText(R.string.notmoved_row_own_failed),
            )
            Unsent.Kind.SUPERSEDED -> ui(
                Title.REPLACED, AppText(R.string.notmoved_superseded), AppText(R.string.notmoved_step_superseded), StepState.ENDED,
                Action.VIEW_NEWER, listOf(Action.VIEW_NEWER), REPLACED, AppText(R.string.notmoved_row_superseded),
            )
        }
    }
}
