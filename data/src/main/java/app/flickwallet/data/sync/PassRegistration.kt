package app.flickwallet.data.sync

import kotlinx.coroutines.CoroutineScope

class PassRegistration<T : Any>(scope: CoroutineScope) {
    private val mailbox = LeadView.Mailbox<T>(scope)
    val active get() = mailbox.active

    fun reserve(id: Long, issue: () -> T) = mailbox.accept(id, issue)
    fun owns(id: Long, tap: T) = mailbox.owns(id, tap)
    fun forget(id: Long) = mailbox.forget(id)
    fun inFlight(id: Long) = mailbox.inFlight(id)
    fun automatic(id: Long, read: suspend (LeadView) -> Unit) = mailbox.automatic(id, read)
    suspend fun registered(id: Long, tap: T, read: suspend (LeadView) -> Unit) =
        mailbox.registered(id, tap, read)

    companion object {
        fun matches(id: Long, address: String, current: Pair<Long, String>?) = PassOrder.matches(id, address, current)
        fun visible(id: Long, selected: Long?, read: () -> Unit) = PassOrder.visible(id, selected, read)
        fun queue(active: Pair<Long, String>?, rest: List<Pair<Long, String>>) = PassOrder.queue(active, rest)
    }
}
