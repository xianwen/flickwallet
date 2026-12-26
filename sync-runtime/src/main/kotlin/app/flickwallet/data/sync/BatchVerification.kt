package app.flickwallet.data.sync

import java.math.BigInteger
import app.flickwallet.sync.verification.Qualification
import java.util.Collections
import app.flickwallet.proof.NativeCommit

class BatchVerification<A : Any> private constructor(
    private val native: A, private val required: Set<A>, private val observations: Map<Long, Sample<A>>,
    val block: Long?, private val push: Boolean,
) {
    class Sample<A : Any>(amounts: Map<A, BigInteger?>, val height: Long?, val failures: Int, val historyFailures: Int) {
        val amounts: Map<A, BigInteger?> = Collections.unmodifiableMap(LinkedHashMap(amounts))
    }

    private val opened = HashMap<Long, Projection<A>>()
    private val projected = HashSet<Long>()
    private val eligible = LinkedHashSet<Long>()
    private val pending = HashSet<Long>()
    private var sealed = false

    fun decoded(id: Long) = observations[id]?.let { sample -> Qualification.complete(required, sample.amounts, sample.height) } == true

    fun open(id: Long, target: Any, suppressRise: Boolean): Projection<A>? {
        check(!sealed && id !in opened)
        val facts = observations[id] ?: return null
        if (!decoded(id)) return null
        return Projection.issue(this, id, target, suppressRise, facts).also { opened[id] = it }
    }

    fun applied(id: Long) {
        check(!sealed)
        val projection = opened.getValue(id)
        val stored = projection.consume()
        val sample = observations.getValue(id)
        if (push) return
        if (stored) projected += id
        if (stored && sample.failures == 0) eligible += id
    }

    fun pendingFailed(id: Long) {
        check(!sealed)
        pending += id
        eligible -= id
    }

    fun recovered(scope: Collection<Long>, reached: Set<Long>) {
        restrict(scope, reached)
        for (id in reached) {
            val sample = observations[id] ?: continue
            if (id in projected && id !in pending && sample.failures == sample.historyFailures) eligible += id
        }
    }

    fun restrict(scope: Collection<Long>, reached: Set<Long>) {
        check(!sealed)
        eligible.removeAll { it in scope && it !in reached }
    }

    fun progress(id: Long, before: Long, current: Long?, reach: Long, range: Long) {
        check(!sealed)
        if (before < reach - range && (current ?: before) < reach) eligible -= id
    }

    fun finish() = Credit.close(this)

    class Credit private constructor(private val targets: Map<Long, Any>) {
        val ids: Set<Long> get() = targets.keys
        private var taken = false

        @Synchronized @JvmSynthetic fun take(): Map<Long, Any> {
            check(!taken)
            taken = true
            return targets
        }

        internal companion object {
            @JvmSynthetic fun close(owner: BatchVerification<*>): Credit = synchronized(owner) {
                check(!owner.sealed)
                owner.sealed = true
                Credit(Collections.unmodifiableMap(owner.eligible.associateWith { owner.opened.getValue(it).target }))
            }
        }
    }

    class Projection<A : Any> private constructor(
        val id: Long, internal val target: Any, val block: Long?, val native: A,
        val amounts: Map<A, BigInteger>, private val suppressed: Boolean,
    ) {
        private var started = false
        private var stale = false
        private var receipt: Receipt? = null
        private var consumed = false

        @Synchronized fun begin(repository: Any, stored: Long?): Boolean {
            check(!started && target === repository)
            started = true
            stale = stored != null && block != null && stored > block
            return !stale
        }

        fun rise(oldUnits: BigInteger?, oldHeight: Long?): BigInteger? {
            check(started && !stale)
            if (suppressed || oldUnits == null || (block != null && oldHeight != null && block <= oldHeight)) return null
            return amounts[native]?.minus(oldUnits)?.takeIf { it.signum() > 0 }
        }

        @JvmSynthetic @Synchronized fun committed(record: NativeCommit) {
            check(started && !stale && !consumed && receipt == null)
            receipt = Receipt.accept(this, record)
        }

        @JvmSynthetic @Synchronized internal fun consume(): Boolean {
            check(started && !consumed)
            consumed = true
            if (stale) return false
            return checkNotNull(receipt).disposition != Disposition.RETIRED
        }

        internal companion object {
            @JvmSynthetic internal fun <A : Any> issue(owner: BatchVerification<A>, id: Long, target: Any,
                suppressed: Boolean, sample: Sample<A>): Projection<A> {
                check(owner.observations[id] === sample)
                val rows = LinkedHashMap<A, BigInteger>()
                for ((asset, units) in sample.amounts) if (asset in owner.required && units != null) rows[asset] = units
                return Projection(id, target, sample.height, owner.native, Collections.unmodifiableMap(rows), suppressed)
            }
        }
    }

    private class Receipt private constructor(val disposition: Disposition, val revision: Long) {
        companion object {
            fun accept(projection: Projection<*>, record: NativeCommit): Receipt {
                check(record.nonce === projection && record.revision >= 0)
                return Receipt(record.disposition, record.revision)
            }
        }
    }

    companion object {
        @JvmSynthetic fun <A : Any> batch(native: A, required: Collection<A>, observations: Map<Long, Sample<A>>,
            known: Long?): BatchVerification<A> {
            val samples = observations.mapValues { (_, fact) ->
                if (known == null || fact.height != null) fact else Sample(fact.amounts, known, fact.failures, fact.historyFailures)
            }
            return BatchVerification(native, required.toSet() + native, samples, samples.values.mapNotNull { it.height }.maxOrNull() ?: known, false)
        }
        @JvmSynthetic fun <A : Any> push(native: A, id: Long, amount: BigInteger, block: Long) =
            BatchVerification(native, setOf(native), mapOf(id to Sample(mapOf(native to amount), block, 0, 0)), block, true)
    }
}
