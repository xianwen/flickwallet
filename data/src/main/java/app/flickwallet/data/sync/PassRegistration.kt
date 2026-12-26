package app.flickwallet.data.sync

import kotlinx.coroutines.CoroutineScope

import app.flickwallet.time.Clock
class PassRegistration<T : Any>(scope: CoroutineScope) {
    private val mailbox = LeadView.Mailbox<T>(scope)
    val active get() = mailbox.active

    fun reserve(id: Long, issue: () -> T) = mailbox.accept(id, issue)
    fun owns(id: Long, tap: T) = mailbox.owns(id, tap)
    fun forget(id: Long) = mailbox.forget(id)
    fun inFlight(id: Long) = mailbox.inFlight(id)
    fun due(id: Long?, eligible: (Long) -> Boolean) = mailbox.due(id, eligible)
    fun show(id: Long, clock: Clock, last: () -> Long?, member: () -> Boolean,
        recent: suspend () -> Unit, read: suspend (LeadView) -> Unit) = mailbox.show(id, clock, last, member, recent, read)
    fun swipe(id: Long, current: () -> Boolean, read: suspend (LeadView) -> Unit) = mailbox.swipe(id, current, read)
    fun automatic(id: Long, read: suspend (LeadView) -> Unit) = mailbox.automatic(id, read)
    suspend fun registered(id: Long, tap: T, read: suspend (LeadView) -> Unit) =
        mailbox.registered(id, tap, read)

    companion object {
        fun matches(id: Long, address: String, current: Pair<Long, String>?) = PassOrder.matches(id, address, current)
        fun visible(id: Long, selected: Long?, read: () -> Unit) = PassOrder.visible(id, selected, read)
        fun queue(active: Pair<Long, String>?, rest: List<Pair<Long, String>>) = PassOrder.queue(active, rest)
    }
}
