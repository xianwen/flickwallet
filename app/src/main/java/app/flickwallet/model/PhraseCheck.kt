package app.flickwallet.model

import kotlin.random.Random

object PhraseCheck {
    const val CHIPS = 6

    fun chips(words: List<String>, positions: List<Int>, random: Random = Random.Default): List<Int> {
        val asked = positions.mapNotNullTo(HashSet()) { words.getOrNull(it) }
        val (clear, clashing) = words.indices.filter { it !in positions }.shuffled(random)
            .partition { words[it] !in asked }
        val others = (clear + clashing).take((CHIPS - positions.size).coerceAtLeast(0))
        return (positions + others).shuffled(random)
    }

    fun accepts(words: List<String>, positions: List<Int>, slot: Int, tapped: Int): Boolean {
        val want = positions.getOrNull(slot)?.let { words.getOrNull(it) } ?: return false
        return words.getOrNull(tapped) == want
    }
}
