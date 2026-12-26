package app.flickwallet.sync.verification

import java.math.BigInteger

object Qualification {
    enum class Missing { GROUP, HEIGHT, PARTIAL, BRANCH, STALE, PENDING, FINALITY, RETIRED }
    data class View(val height: Long, val hash: String)
    data class Anchor(val view: View, val ancestor: View?)
    class Facts<A : Any>(val height: Long?, val units: Map<A, BigInteger?>)

    fun <A : Any> complete(required: Set<A>, amounts: Map<A, BigInteger?>, height: Long?) =
        height != null && height >= 0 && required.all { (amounts[it]?.signum() ?: -1) >= 0 }

    fun <A : Any> reject(required: Set<A>, sample: Facts<A>?, anchor: Anchor?, previous: View?): Missing? {
        if (sample == null) return Missing.GROUP
        val height = sample.height ?: return Missing.HEIGHT
        if (height < 0 || anchor == null || anchor.view.height != height || anchor.view.hash.isBlank()) return Missing.BRANCH
        if (!complete(required, sample.units, height)) return Missing.PARTIAL
        if (previous != null) {
            if (height < previous.height) return Missing.STALE
            if (height == previous.height && previous != anchor.view) return Missing.BRANCH
            if (height > previous.height && anchor.ancestor != previous) return Missing.BRANCH
        }
        return null
    }

    fun rise(old: BigInteger?, current: BigInteger, before: View?, view: View): BigInteger? {
        if (old == null || before == null || view.height <= before.height) return null
        return (current - old).takeIf { it.signum() > 0 }
    }
}
