package app.flickwallet.sync.history

object Descent {
    fun next(frontier: Long, end: Long, width: Long, origin: Long): LongRange? {
        require(width > 0 && origin >= 0 && frontier >= -1)
        if (end <= frontier || end < origin) return null
        return maxOf(origin, frontier + 1, end - width + 1)..end
    }

    fun matches(before: String, after: String, halves: Int, complete: Boolean): Boolean =
        complete && halves == 2 && before.isNotBlank() && before == after

    fun parentRemainder(expected: String, parents: List<Pair<String, String>>, limit: Int): String? {
        require(limit > 0 && parents.size in 1..limit)
        var edge = expected
        for ((hash, parent) in parents) {
            if (hash != edge || parent.isBlank()) return null
            edge = parent
        }
        return edge
    }

    enum class Quiet { WITNESSED, UNRESOLVED }
    fun quiet(explicitEnd: Boolean, retainedToOrigin: Boolean, attested: Boolean): Quiet =
        if (explicitEnd && retainedToOrigin && attested) Quiet.WITNESSED else Quiet.UNRESOLVED
}
