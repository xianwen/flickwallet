package app.flickwallet.observation

import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

interface RefreshView<T : RefreshView<T>> {
    enum class Mark { RETIRED, SKIPPED, SHOWN, FAILED }
    fun settlement(wallet: Long, mark: Mark, now: Long, shown: Map<Long, Long>): T
    fun withoutSpinner(wallet: Long): T
    fun ended(wallet: Long, ok: Boolean): T
}

@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
fun <S, T> StateFlow<S>.view(select: (S) -> T): StateFlow<T> = object : StateFlow<T> {
    override val value get() = select(this@view.value)
    override val replayCache get() = listOf(value)
    override suspend fun collect(collector: FlowCollector<T>): Nothing {
        this@view.map(select).distinctUntilChanged().collect(collector)
        error("StateFlow completed")
    }
}
