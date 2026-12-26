package app.flickwallet.data.sync

import kotlinx.coroutines.CoroutineScope
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.rpc.RpcException

class SyncDriver(scope: CoroutineScope, private val clock: Clock, scheduler: Scheduler) :
    WorkDriver(scope, clock, scheduler) {
    public override fun outcomeOf(e: Throwable): Scheduler.Outcome = when (e) {
        is RpcException.RateLimited -> Scheduler.Outcome.RateLimited(e.retryAfterMs)
        is RpcException.AllBackingOff -> Scheduler.Outcome.RateLimited((e.nextTryAtMs - clock.monoMs()).coerceAtLeast(Scheduler.RETRY_AFTER_MIN_MS), byServer = false)
        is RpcException.AllFailed -> if (e.last is RpcException.RateLimited) Scheduler.Outcome.RateLimited((e.last as RpcException.RateLimited).retryAfterMs) else Scheduler.Outcome.Failed
        else -> Scheduler.Outcome.Failed
    }
}
