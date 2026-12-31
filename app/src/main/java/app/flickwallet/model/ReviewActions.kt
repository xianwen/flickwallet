package app.flickwallet.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.reflect.KProperty

internal class ReviewActions<P : Any>(
    private val signing: () -> Boolean,
    private val current: (P, Boolean) -> Boolean,
) {
    private class Offer<P>(val plan: P, val warning: Boolean) {
        var armed by mutableStateOf(false)
    }

    private class Revision<P> { var offer: Offer<P>? = null }
    private var revision by mutableStateOf(Revision<P>())
    private var visit by mutableStateOf(Any())

    fun retirePlan() {
        revision = Revision()
    }

    fun armedFor(plan: P?): Boolean = revision.offer?.let { it.plan == plan && it.armed } == true

    fun invalidate() {
        retirePlan()
        visit = Any()
    }

    class Command(val confirm: Boolean, val run: () -> Unit)

    fun command(plan: P, warning: Boolean, sign: (P) -> Unit): Command {
        val issued = revision.offer?.takeIf { it.plan == plan && it.warning == warning }
            ?: Offer(plan, warning).also { revision.offer = it }
        val confirm = issued.armed
        val armOnly = warning && !confirm
        return Command(confirm) {
            if (revision.offer === issued && issued.armed == confirm && !signing() && current(plan, warning)) {
                if (armOnly) issued.armed = true else {
                    invalidate()
                    sign(plan)
                }
            }
        }
    }

    fun exit(leave: () -> Unit): () -> Unit {
        val issued = visit
        return {
            if (visit === issued && !signing()) {
                invalidate()
                leave()
            }
        }
    }
}

internal class ReviewInput<T>(initial: T, private val changed: () -> Unit) {
    private var value by mutableStateOf(initial)
    operator fun getValue(owner: Any?, property: KProperty<*>): T = value
    operator fun setValue(owner: Any?, property: KProperty<*>, next: T) {
        if (value != next) {
            value = next
            changed()
        }
    }
}
