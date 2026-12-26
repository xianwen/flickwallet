package app.flickwallet.data.send

sealed interface Corroboration<out V> {
    class Agreed<V> private constructor(val answers: List<V>) : Corroboration<V> {
        internal companion object {
            @JvmSynthetic internal fun <V : Any> issue(answers: List<V>) = Agreed(java.util.List.copyOf(answers))
        }
    }

    class Contradicted<V> private constructor(val answer: V) : Corroboration<V> {
        internal companion object {
            @JvmSynthetic internal fun <V : Any> issue(answer: V) = Contradicted(answer)
        }
    }

    data object Short : Corroboration<Nothing>
}

suspend fun <P, V : Any> corroborate(needs: Int, first: V, others: List<P>, ask: suspend (P) -> V?, negative: (V) -> Boolean): Corroboration<V> {
    val need = needs.coerceIn(1, others.size + 1)
    val agreed = arrayListOf(first)
    for (p in others) {
        if (agreed.size >= need) break
        val a = ask(p) ?: continue
        if (!negative(a)) return Corroboration.Contradicted.issue(a)
        agreed += a
    }
    return if (agreed.size >= need) Corroboration.Agreed.issue(agreed) else Corroboration.Short
}
