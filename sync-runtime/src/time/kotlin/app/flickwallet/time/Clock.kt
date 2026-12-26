package app.flickwallet.time

interface Clock {
    fun nowMs(): Long
    fun monoMs(): Long
    fun elapsedMs(): Long = monoMs()
}

@JvmInline value class WallInstant(val millis: Long)
@JvmInline value class ElapsedInstant(val millis: Long)
@JvmInline value class Sequence(val tick: Long) : Comparable<Sequence> {
    override fun compareTo(other: Sequence) = tick.compareTo(other.tick)
}

class Deadline private constructor(
    private val clock: Clock,
    private val start: ElapsedInstant,
    private val allowance: Long,
) {
    fun elapsedMs(): Long = (clock.elapsedMs() - start.millis).coerceAtLeast(0)
    fun remainingMs(): Long = (allowance - elapsedMs()).coerceAtLeast(0)

    companion object {
        fun start(clock: Clock, allowance: Long): Deadline =
            Deadline(clock, ElapsedInstant(clock.elapsedMs()), allowance.coerceAtLeast(0))
    }
}
