package app.flickwallet.testclock

import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestDispatcher

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun requireVirtual(call: String) {
    val dispatcher = coroutineContext[ContinuationInterceptor]
    check(dispatcher is TestDispatcher || dispatcher is ClockDispatcher) {
        "$call runs on $dispatcher, where it would wait on the real clock. Run it under runTest " +
            "(or pass the test's dispatcher to the code under test); wait for a real thread with Handoff.kt."
    }
}

suspend fun delay(ms: Long) {
    requireVirtual("delay($ms)")
    kotlinx.coroutines.delay(ms)
}

suspend fun <T> withTimeout(ms: Long, block: suspend CoroutineScope.() -> T): T {
    requireVirtual("withTimeout($ms)")
    return kotlinx.coroutines.withTimeout(ms, block)
}

suspend fun <T> withTimeoutOrNull(ms: Long, block: suspend CoroutineScope.() -> T): T? {
    requireVirtual("withTimeoutOrNull($ms)")
    return kotlinx.coroutines.withTimeoutOrNull(ms, block)
}
