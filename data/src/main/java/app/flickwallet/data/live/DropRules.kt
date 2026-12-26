package app.flickwallet.data.live

import app.flickwallet.data.eth.EthParse
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.rpc.RpcResult

import app.flickwallet.data.rpc.RpcCodec
import app.flickwallet.data.store.TxStatus
data class DropPolicy(
    val windowMs: Long = 3 * 60 * 60_000L,
    val minChecks: Int = 12,
    val spacingMs: Long = 60_000L,
    val gapCreditMs: Long = 15 * 60_000L,
)

object DropRules {
    enum class Seen { MINED, KNOWN, NONCE_USED, UNKNOWN }

    sealed interface Verdict {
        data class Mined(val index: Int) : Verdict
        data object Known : Verdict
        data object NonceUsed : Verdict
        data object UnknownEverywhere : Verdict
        data object NoVerdict : Verdict
    }

    enum class Resend { ACCEPTED, KNOWN, NONCE_TAKEN, REFUSED, NO_ANSWER }

    data class Streak(val checks: Int = 0, val ms: Long = 0, val at: Long? = null) {
        val empty: Boolean get() = checks == 0 && ms == 0L && at == null
    }

    private val QUANTITY = Regex("^0x[0-9a-fA-F]{1,16}$")

    fun nonce(v: JsonValue?): Long? {
        val s = (v as? JsonValue.Str)?.value ?: return null
        if (!QUANTITY.matches(s)) return null
        return s.substring(2).toULong(16).takeIf { it <= Long.MAX_VALUE.toULong() }?.toLong()
    }

    fun nonce(r: RpcResult?): Long? = nonce((r as? RpcResult.Ok)?.value)

    fun isReceipt(v: JsonValue): Boolean = v is JsonValue.Obj && runCatching { EthParse.receipt(v) != null }.getOrDefault(false)

    sealed interface Answer {
        data class Valid(val receipt: JsonValue?, val known: Boolean, val nonce: Long) : Answer

        data class Mined(val receipt: JsonValue) : Answer
        data object NoAnswer : Answer
    }

    fun answer(results: List<RpcResult>?): Answer {
        if (results == null || results.size < 3) return Answer.NoAnswer
        val r = (results[0] as? RpcResult.Ok)?.value ?: return Answer.NoAnswer
        if (!r.isNull) return if (isReceipt(r)) Answer.Mined(r) else Answer.NoAnswer
        val t = (results[1] as? RpcResult.Ok)?.value ?: return Answer.NoAnswer
        val known = when {
            t.isNull -> false
            t is JsonValue.Obj && t["hash"] is JsonValue.Str -> true
            else -> return Answer.NoAnswer
        }
        val n = nonce(results[2]) ?: return Answer.NoAnswer
        return Answer.Valid(null, known, n)
    }

    fun seen(a: Answer, ourNonce: Long): Seen? = when (a) {
        is Answer.Mined -> Seen.MINED
        Answer.NoAnswer -> null
        is Answer.Valid -> when {
            a.known -> Seen.KNOWN
            a.nonce > ourNonce -> Seen.NONCE_USED
            else -> Seen.UNKNOWN
        }
    }

    fun seen(receipt: RpcResult?, tx: RpcResult?, nonce: RpcResult?, ourNonce: Long): Seen? =
        seen(answer(listOf(receipt ?: RpcResult.Err(0, ""), tx ?: RpcResult.Err(0, ""), nonce ?: RpcResult.Err(0, ""))), ourNonce)

    fun quorum(configured: Int): Int = if (configured >= 2) 2 else 1

    fun verdict(answers: List<Seen?>, quorum: Int): Verdict {
        answers.indexOfFirst { it == Seen.MINED }.takeIf { it >= 0 }?.let { return Verdict.Mined(it) }
        if (answers.any { it == Seen.KNOWN }) return Verdict.Known
        if (answers.any { it == Seen.NONCE_USED }) return Verdict.NonceUsed
        val valid = answers.count { it == Seen.UNKNOWN }
        return if (valid >= quorum) Verdict.UnknownEverywhere else Verdict.NoVerdict
    }

    private val KNOWN_MESSAGES = listOf("already known", "already imported", "alreadyknown")
    private val KNOWN_TX = Regex("(^|[^a-z])known transaction")
    private val NONCE_MESSAGES = listOf("nonce too low", "oldnonce", "replacement transaction underpriced", "replacement underpriced")

    fun isKnownMessage(m: String) = m.lowercase().let { l -> KNOWN_MESSAGES.any { it in l } || KNOWN_TX.containsMatchIn(l) }

    fun isNonceTooLow(m: String) = m.lowercase().let { "nonce too low" in it || "oldnonce" in it }

    fun isNonceTakenMessage(m: String) = m.lowercase().let { l -> NONCE_MESSAGES.any { it in l } }

    fun resend(hash: String, answers: List<RpcResult?>): Resend {
        val cleaned = answers.map { if (it is RpcResult.Err && it.code == RpcCodec.MISSING_RESULT) null else it }
        val errors = cleaned.filterIsInstance<RpcResult.Err>()
        if (errors.any { isNonceTakenMessage(it.message) }) return Resend.NONCE_TAKEN
        if (cleaned.any { (it as? RpcResult.Ok)?.value?.stringOrNull.equals(hash, ignoreCase = true) }) return Resend.ACCEPTED
        if (errors.any { isKnownMessage(it.message) }) return Resend.KNOWN
        if (cleaned.isNotEmpty() && errors.size == cleaned.size) return Resend.REFUSED
        return Resend.NO_ANSWER
    }

    fun dropNow(streak: Streak, verdict: Verdict, higherInFlight: Boolean, nowMs: Long, policy: DropPolicy): Boolean =
        verdict == Verdict.UnknownEverywhere && !higherInFlight && !expired(streak, nowMs, policy) &&
            streak.checks >= policy.minChecks && streak.ms >= policy.windowMs

    fun expired(streak: Streak, nowMs: Long, policy: DropPolicy): Boolean =
        streak.at != null && nowMs - streak.at > 4 * policy.gapCreditMs

    fun step(streak: Streak, verdict: Verdict, resend: Resend?, nowMs: Long, policy: DropPolicy): Streak = when (verdict) {
        is Verdict.Mined, Verdict.Known -> Streak()
        Verdict.NonceUsed, Verdict.NoVerdict -> streak
        Verdict.UnknownEverywhere -> when (resend) {
            Resend.KNOWN -> Streak()
            Resend.ACCEPTED, Resend.REFUSED -> {
                val base = if (expired(streak, nowMs, policy)) Streak() else streak
                val gap = base.at?.let { (nowMs - it).coerceIn(0, policy.gapCreditMs) } ?: 0L
                Streak(base.checks + 1, base.ms + gap, nowMs)
            }
            Resend.NONCE_TAKEN, Resend.NO_ANSWER, null -> streak
        }
    }

    enum class Route {
        REPLACED_CHECK,

        KNOWN,

        DROP_CHECK,

        AS_TODAY,
    }

    fun route(ourNonce: Long?, chainNonce: Long?, known: Boolean?, lastCheckMs: Long?, nowMs: Long, policy: DropPolicy): Route = when {
        ourNonce != null && chainNonce != null && chainNonce > ourNonce -> Route.REPLACED_CHECK
        known == true -> Route.KNOWN
        known == false && ourNonce != null && chainNonce != null &&
            (lastCheckMs == null || nowMs < lastCheckMs || nowMs - lastCheckMs >= policy.spacingMs) -> Route.DROP_CHECK
        else -> Route.AS_TODAY
    }

    fun known(r: RpcResult?): Boolean? {
        val v = (r as? RpcResult.Ok)?.value ?: return null
        return when {
            v.isNull -> false
            v is JsonValue.Obj && v["hash"] is JsonValue.Str -> true
            else -> null
        }
    }

    sealed interface ReplacedStep {
        data class Mined(val index: Int) : ReplacedStep
        data object Replace : ReplacedStep

        data object Remember : ReplacedStep
        data object Forget : ReplacedStep
    }

    fun replaced(seen: List<Seen?>, seenBefore: Boolean): ReplacedStep {
        seen.indexOf(Seen.MINED).takeIf { it >= 0 }?.let { return ReplacedStep.Mined(it) }
        val used = seen.count { it == Seen.NONCE_USED }
        if (used == 0 || seen.any { it == Seen.KNOWN }) return ReplacedStep.Forget
        return if (used >= 2 || seenBefore) ReplacedStep.Replace else ReplacedStep.Remember
    }

    enum class Revive { APPLY_RECEIPT, UNDROP, OPEN, SETTLED_OR_WAIT }

    fun revive(status: TxStatus, nonce: Long, receipt: RpcResult?, chainNonce: Long?, higherInFlight: Boolean): Revive {
        val v = (receipt as? RpcResult.Ok)?.value ?: return Revive.OPEN
        if (!v.isNull) return if (isReceipt(v)) Revive.APPLY_RECEIPT else Revive.OPEN
        if (status == TxStatus.DROPPED && chainNonce != null && nonce >= chainNonce && higherInFlight) return Revive.UNDROP
        return Revive.SETTLED_OR_WAIT
    }

    fun deadHorizon(finalNonce: Long?, openNonces: List<Long>): Long? = finalNonce?.let { f -> minOf(f, openNonces.minOrNull() ?: f) }
}
