package app.flickwallet.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.flickwallet.data.send.PlanResult
import app.flickwallet.data.send.SendPlan
import app.flickwallet.ui.ButtonAction
import java.math.BigInteger

internal class DraftMax {
    var request by mutableStateOf(Request())
        private set
    var action by mutableStateOf<ButtonAction>(ButtonAction.Disabled(null))
        private set

    fun cancel() {
        request = Request()
        action = ButtonAction.Disabled(null)
    }

    fun begin(fill: (BigInteger) -> Unit): Request {
        val issued = Request(fill)
        request = issued
        action = issued.action(true) {
            action = ButtonAction.Disabled(null)
            issued.applyPlan()
        }
        return issued
    }

    inner class Request(private val fill: ((BigInteger) -> Unit)? = null) {
        val current: Boolean get() = request === this
        var requested by mutableStateOf(false)
            private set
        private var amount: BigInteger? = null

        fun applyPlan() {
            val units = amount ?: return
            complete { checkNotNull(fill)(units) }
        }

        fun action(enabled: Boolean, start: () -> Unit) = ButtonAction.of(enabled && !requested, {
            if (current && !requested) {
                requested = true
                start()
            }
        })

        fun complete(apply: () -> Unit) {
            if (current && requested) {
                cancel()
                apply()
            }
        }

        fun publish(result: PlanResult<SendPlan>?, reason: (PlanResult.Refused) -> String) {
            if (!current || amount != null) return
            if (result !is PlanResult.Ok) {
                cancel()
                action = ButtonAction.Disabled((result as? PlanResult.Refused)?.let(reason))
                return
            }
            amount = result.plan.amount
            applyPlan()
        }
    }
}
