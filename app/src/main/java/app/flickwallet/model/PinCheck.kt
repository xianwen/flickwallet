package app.flickwallet.model

internal data class PinCheckState(val anchorMs: Long, val gap: Int = 0, val on: Boolean = true) {
    fun dueAt(): Long = anchorMs + GAPS_DAYS[gap.coerceAtMost(GAPS_DAYS.lastIndex)] * DAY

    fun afterCheck(nowMs: Long): PinCheckState = copy(anchorMs = nowMs, gap = gap + 1)

    fun afterCorrectPin(nowMs: Long): PinCheckState = copy(anchorMs = nowMs)

    fun encode(): String = "1 $anchorMs $gap ${if (on) 1 else 0}"

    companion object {
        private const val DAY = 24 * 3600 * 1000L
        private val GAPS_DAYS = longArrayOf(3, 7, 14, 30, 90)

        fun decode(s: String?): PinCheckState? {
            val p = s?.split(' ') ?: return null
            if (p.size != 4 || p[0] != "1") return null
            return PinCheckState(p[1].toLongOrNull() ?: return null, p[2].toIntOrNull()?.coerceAtLeast(0) ?: return null, p[3] == "1")
        }

        fun shows(state: PinCheckState, nowMs: Long, byFingerprint: Boolean, fingerprintOn: Boolean, appLockOff: Boolean, waiting: Boolean): Boolean =
            byFingerprint && fingerprintOn && !appLockOff && state.on && !waiting && nowMs >= state.dueAt()
    }
}
