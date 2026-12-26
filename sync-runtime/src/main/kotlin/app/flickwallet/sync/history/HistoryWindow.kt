package app.flickwallet.sync.history

import app.flickwallet.data.sync.Disposition
import app.flickwallet.proof.NativeCommit
import app.flickwallet.sync.provider.ProviderSession

class Extent(
    val range: LongRange, val anchor: String, val revision: Long,
    accounts: Map<Long, String>, streams: Set<String>,
) {
    val accounts: Map<Long, String> = java.util.Map.copyOf(accounts)
    val streams: Set<String> = java.util.Set.copyOf(streams)

    init {
        require(range.first >= 0 && !range.isEmpty() && anchor.isNotBlank() && revision >= 0)
        require(accounts.isNotEmpty() && streams.isNotEmpty())
    }

    internal fun matches(current: Extent) = range == current.range && anchor == current.anchor &&
        revision == current.revision && accounts == current.accounts && streams == current.streams
}

class HistoryWindow<D : Any> private constructor(
    private val store: D, private val view: ProviderSession.Observation<*, *>,
    val extent: Extent, parts: Int,
) {
    class Part private constructor(val index: Int) {
        private var used = false
        @Synchronized fun <E : Any> received(items: List<E>): Answer<E> {
            check(!used)
            used = true
            return Answer.issue(this, items)
        }
        internal companion object {
            @JvmSynthetic internal fun issue(index: Int) = Part(index)
        }
    }
    class Answer<E : Any> private constructor(internal val part: Part, internal val items: List<E>) {
        internal companion object {
            @JvmSynthetic internal fun <E : Any> issue(part: Part, items: List<E>) = Answer(part, java.util.List.copyOf(items))
        }
    }
    val queries: List<Part> = java.util.List.copyOf(List(parts) { Part.issue(it) })
    private var answered = false

    @Synchronized fun <E : Any> verified(answers: List<Answer<E>>, anchor: String): WindowDelta<E> {
        check(!answered)
        answered = true
        check(answers.size == queries.size && anchor == extent.anchor)
        check(answers.indices.all { answers[it].part === queries[it] })
        check(view.current() && !view.expired())
        return WindowDelta.seal(this, answers.map { it.items })
    }

    internal fun requireCurrent(target: Any, current: Extent) {
        check(store === target && extent.matches(current))
        check(view.current() && !view.expired())
    }

    internal companion object {
        @JvmSynthetic internal fun <D : Any> issue(store: D, view: ProviderSession.Observation<*, *>, extent: Extent, parts: Int): HistoryWindow<D> {
            require(parts > 0 && view.latest)
            check(view.current() && !view.expired())
            return HistoryWindow(store, view, extent, parts)
        }
    }
}

class WindowDelta<E : Any> private constructor(private val request: HistoryWindow<*>, answers: List<List<E>>) {
    val rows: List<List<E>> = java.util.List.copyOf(answers.map { java.util.List.copyOf(it) })
    val extent get() = request.extent
    private enum class State { READY, APPLYING, RESERVED, COMMITTED }
    private var state = State.READY
    private var committed: NativeCommit? = null

    @Synchronized fun begin(store: Any, current: Extent) {
        check(state == State.READY)
        state = State.APPLYING
        request.requireCurrent(store, current)
    }

    @Synchronized fun reserve(store: Any, current: Extent) {
        check(state == State.APPLYING)
        request.requireCurrent(store, current)
        state = State.RESERVED
    }

    @Synchronized @JvmSynthetic fun afterCommit(record: NativeCommit) {
        check(state == State.RESERVED && record.nonce === this && record.disposition == Disposition.WRITTEN)
        state = State.COMMITTED
        committed = record
    }

    @Synchronized fun committedRevision(): Long = checkNotNull(committed).revision

    internal companion object {
        @JvmSynthetic internal fun <E : Any> seal(window: HistoryWindow<*>, answers: List<List<E>>) = WindowDelta(window, answers)
    }
}
