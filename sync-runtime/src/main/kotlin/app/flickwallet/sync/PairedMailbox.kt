package app.flickwallet.sync

class PairedMailbox private constructor() {
    enum class Kind { BALANCE, RECENT, OLDER }

    internal class Pull(val id: Long, val address: String) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
        companion object Key : kotlin.coroutines.CoroutineContext.Key<Pull>
    }

    internal object Order {
        fun rank(id: Long, selected: Long?, ids: List<Long>, kind: Kind, manual: Boolean): Int {
            if (manual) return 0
            if (kind == Kind.OLDER) return 4
            if (id == selected) return 1
            val at = ids.indexOf(selected)
            return if (at >= 0 && kotlin.math.abs(ids.indexOf(id) - at) == 1) 2 else 3
        }
        fun <T> current(rows: List<T>, selected: Long?, pull: Long?, kind: Kind, id: (T) -> Long): List<T> {
            val ids = rows.map(id)
            return rows.sortedBy { rank(id(it), selected, ids, kind, id(it) == pull) }
        }
    }
}
