package app.flickwallet.model

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

object ImportPhrase {
    data class Token(val start: Int, val end: Int, val complete: Boolean)

    data class Parsed(
        val tokens: List<Token>,
        val words: List<String>,
        val flagged: List<Int>,
        val counted: List<String>,
        val listed: Boolean = true,
    ) {
        val firstFlag: Int? get() = flagged.firstOrNull()

        val ready: Boolean get() = listed && flagged.isEmpty() && counted.size == words.size && (counted.size == 12 || counted.size == 24)
    }

    fun normalize(v: TextFieldValue): TextFieldValue {
        val src = v.text
        val out = StringBuilder(src.length)
        val map = IntArray(src.length + 1)
        for (i in src.indices) {
            map[i] = out.length
            val c = src[i]
            if (c.isWhitespace()) {
                if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
            } else {
                out.append(c.lowercaseChar())
            }
        }
        map[src.length] = out.length
        val text = out.toString()
        if (text == src) return v
        return TextFieldValue(text, TextRange(map[v.selection.start.coerceIn(0, src.length)], map[v.selection.end.coerceIn(0, src.length)]))
    }

    fun tokens(text: String): List<Token> {
        val out = ArrayList<Token>(24)
        var i = 0
        while (i < text.length) {
            if (text[i] == ' ') { i++; continue }
            val start = i
            while (i < text.length && text[i] != ' ') i++
            out += Token(start, i, i < text.length)
        }
        return out
    }

    fun parse(text: String, wordSet: Set<String>): Parsed {
        val tokens = tokens(text)
        val words = tokens.map { text.substring(it.start, it.end) }
        val known = wordSet.isNotEmpty()
        val flagged = if (!known) emptyList() else tokens.indices.filter { tokens[it].complete && words[it] !in wordSet }
        val counted = words.filterIndexed { i, w -> tokens[i].complete || (known && w in wordSet) }
        return Parsed(tokens, words, flagged, counted, known)
    }

    fun counter(n: Int): String? = when {
        n == 0 -> null
        n <= 12 -> "$n / 12"
        else -> "$n / 24"
    }

    fun editing(p: Parsed, caret: Int): Int? = p.tokens.indexOfFirst { caret in it.start..it.end }.takeIf { it >= 0 }

    fun suggestions(word: String?, wordlist: List<String>, wordSet: Set<String>): List<String> =
        if (word.isNullOrEmpty() || word in wordSet) emptyList() else wordlist.asSequence().filter { it.startsWith(word) }.take(4).toList()

    fun choose(v: TextFieldValue, p: Parsed, index: Int, word: String): TextFieldValue {
        val t = p.tokens[index]
        val text = v.text.substring(0, t.start) + word + (if (t.complete) "" else " ") + v.text.substring(t.end)
        return TextFieldValue(text, TextRange(text.length))
    }

    fun pasted(clip: String): TextFieldValue {
        val n = normalize(TextFieldValue(clip)).text.trimEnd()
        val text = if (n.isEmpty()) "" else "$n "
        return TextFieldValue(text, TextRange(text.length))
    }
}
