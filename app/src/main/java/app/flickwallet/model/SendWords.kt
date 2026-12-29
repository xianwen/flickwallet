package app.flickwallet.model

import app.flickwallet.R
import app.flickwallet.data.format.RejectText
import app.flickwallet.data.send.BroadcastGuard

object SendWords {
    private val exact: Map<String, Int> = mapOf(BroadcastGuard.MISMATCH_ERROR to R.string.unsent_mismatch) +
        TronSendWords.exact + SolanaSendWords.exact

    private val patterns: List<Pair<Regex, Int>> = SolanaSendWords.patterns

    fun of(english: String?): String? {
        if (english == null) return null
        exact[english]?.let { return AppText(it) }
        for ((re, id) in patterns) re.matchEntire(english)?.let { return AppText(id, it.groupValues[1]) }
        return english
    }

    fun knows(english: String): Boolean = english in exact || patterns.any { it.first.matches(english) }

    fun rejectReason(message: String?): String = RejectText.kind(message).text()

    fun rejectShort(message: String?): String = RejectText.kind(message).short()
}
