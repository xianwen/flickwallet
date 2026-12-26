package app.flickwallet.model

internal class AuthGate {
    internal lateinit var gateOf: () -> KeyGate
    val gate: KeyGate get() = gateOf()

    internal val promptsAsked = java.util.concurrent.atomic.AtomicInteger()

    internal val authPrompts = java.util.concurrent.atomic.AtomicInteger()

    internal suspend fun <T> counted(block: suspend () -> T): T {
        authPrompts.incrementAndGet()
        try {
            return block()
        } finally {
            lastPromptEndMs = android.os.SystemClock.elapsedRealtime()
            authPrompts.decrementAndGet()
        }
    }

    @Volatile private var lastPromptEndMs = Long.MIN_VALUE / 2

    internal fun promptBusy(): Boolean =
        authPrompts.get() > 0 || android.os.SystemClock.elapsedRealtime() - lastPromptEndMs < 5_000
}
