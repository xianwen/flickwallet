package app.flickwallet.screens.secret

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import java.util.concurrent.atomic.AtomicInteger

object SecretProbe {
    val live = AtomicInteger()

    val everLive = AtomicInteger()

    val violations = AtomicInteger()

    fun reset() {
        live.set(0)
        violations.set(0)
    }

    @Composable
    fun Live(hasContent: Boolean) {
        DisposableEffect(hasContent) {
            if (hasContent) {
                live.incrementAndGet()
                everLive.incrementAndGet()
            }
            onDispose { if (hasContent) live.decrementAndGet() }
        }
    }
}
