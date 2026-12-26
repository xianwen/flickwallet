package app.flickwallet.model

import app.flickwallet.data.format.Money
import app.flickwallet.data.format.Unsent
import app.flickwallet.data.store.TxRow
import app.flickwallet.ui.Dir
import app.flickwallet.ui.StepState

object UnsentText {
    const val DIDNT = "Didn't go through"
    const val REPLACED = "Replaced"
    const val SPEED_UP_DROPPED = "Speed up dropped"

    enum class Action(val label: String) {
        SEND_AGAIN("Send again"),
        VIEW_ACTIVITY("View activity"),
        VIEW_OTHER("View other send"),
        VIEW_ORIGINAL("View original send"),
        VIEW_EARLIER("View earlier send"),
        VIEW_NEWER("View newer send"),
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
    ) {
        fun spokenAmount(amount: String): String = if (title == DIDNT) "$amount, didn't go through" else amount
    }

    fun of(row: TxRow, state: Unsent.State, speedUp: Boolean = state.samePayment, sendAgainAllowed: Boolean = true): Ui {
        val amount = Money.reviewWithUnit(row.amount, row.asset)
        val link = state.link
        fun ui(
            title: String, explanation: String, lastStep: String, marker: StepState, sent: Action, detail: List<Action>,
            rowVerb: String, rowStatus: String,
        ): Ui {
            val linked = { a: Action -> if (a == Action.SEND_AGAIN) sendAgainAllowed else a == Action.VIEW_ACTIVITY || link != null }
            return Ui(
                title, explanation, lastStep, marker, state.stepAtMs,
                if (linked(sent)) sent else Action.VIEW_ACTIVITY, detail.filter(linked), link, rowVerb, rowStatus,
                if (marker == StepState.ENDED) Dir.ENDED else Dir.FAILED,
            )
        }
        return when (state.kind) {
            Unsent.Kind.DROPPED -> ui(
                DIDNT, "Ethereum dropped this send. Nothing left your wallet.", "Dropped", StepState.FAILED,
                Action.SEND_AGAIN, listOf(Action.SEND_AGAIN), DIDNT, "Dropped",
            )
            Unsent.Kind.DROPPED_EARLIER_WAITING -> if (speedUp) ui(
                SPEED_UP_DROPPED, "Your original send is still waiting.", "Dropped", StepState.ENDED,
                Action.VIEW_ORIGINAL, listOf(Action.VIEW_ORIGINAL), DIDNT, "Dropped",
            ) else ui(
                DIDNT, "Ethereum dropped this send. Your earlier send is waiting again.", "Dropped", StepState.FAILED,
                Action.VIEW_EARLIER, listOf(Action.VIEW_EARLIER), DIDNT, "Dropped",
            )
            Unsent.Kind.REPLACED_OTHER -> ui(
                DIDNT, "Another transaction from this wallet confirmed first, so this $amount wasn't sent.",
                "Another transaction confirmed", StepState.FAILED, Action.VIEW_ACTIVITY, emptyList(),
                DIDNT, "Another transaction confirmed first",
            )
            Unsent.Kind.OWN_SAME_PAYMENT -> ui(
                REPLACED, "Your other send went through, so this one won't. It cost nothing.", "Other send confirmed", StepState.ENDED,
                Action.VIEW_OTHER, listOf(Action.VIEW_OTHER), REPLACED, "Your other send went through",
            )
            Unsent.Kind.OWN_DIFFERENT_PAYMENT -> ui(
                DIDNT, "Your other send used its place and confirmed. This $amount wasn't sent.", "Other send confirmed", StepState.FAILED,
                Action.SEND_AGAIN, listOf(Action.VIEW_OTHER, Action.SEND_AGAIN), DIDNT, "Your other send used its place",
            )
            Unsent.Kind.OWN_FAILED -> ui(
                DIDNT, "Your other send took its place but failed. This one cost nothing.", "Other send failed", StepState.FAILED,
                Action.VIEW_OTHER, listOf(Action.VIEW_OTHER), DIDNT, "Your other send failed",
            )
            Unsent.Kind.SUPERSEDED -> ui(
                REPLACED, "Your newer send took its place. Only one of the two can go through.", "Newer send took its place", StepState.ENDED,
                Action.VIEW_NEWER, listOf(Action.VIEW_NEWER), REPLACED, "Your newer send took its place",
            )
        }
    }
}
