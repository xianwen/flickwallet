package app.flickwallet.data.sync

import kotlin.math.ceil
import app.flickwallet.data.rpc.TokenBucket

class BucketBudget(private val bucket: () -> TokenBucket?, private val reserve: Double) : Budget {
    fun reserveFor(p: Priority): Double = when (p) {
        Priority.USER -> 0.0
        Priority.BACKFILL -> reserve
        else -> reserve / 2
    }

    private fun needed(cost: Int, p: Priority, b: TokenBucket): Double {
        val want = cost + reserveFor(p)
        return if (want <= b.burst) want else b.burst.toDouble()
    }

    override fun allows(cost: Int, p: Priority): Boolean {
        val b = bucket() ?: return true
        return b.available() + 1e-9 >= needed(cost, p, b)
    }

    override fun waitMs(cost: Int, p: Priority): Long {
        val b = bucket() ?: return 0
        return b.waitMs(ceil(needed(cost, p, b)).toInt())
    }
}
