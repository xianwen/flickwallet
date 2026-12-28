package app.flickwallet.model

import kotlin.random.Random

object PhraseCheck {
    const val STEPS = 3

    const val CHOICES = 6

    fun positions(size: Int, random: Random = Random.Default): List<Int> =
        (0 until size).shuffled(random).take(STEPS).sorted()

    fun choices(words: List<String>, asked: Int, random: Random = Random.Default): List<Int> {
        val seen = hashSetOf(words[asked])
        val others = words.indices.shuffled(random).filter { it != asked && seen.add(words[it]) }.take(CHOICES - 1)
        return (others + asked).shuffled(random)
    }

    fun accepts(words: List<String>, asked: Int, tapped: Int): Boolean {
        val want = words.getOrNull(asked) ?: return false
        return words.getOrNull(tapped) == want
    }
}
