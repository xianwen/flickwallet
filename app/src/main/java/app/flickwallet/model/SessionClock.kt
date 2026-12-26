package app.flickwallet.model

import android.os.SystemClock
import app.flickwallet.data.rpc.Clock

internal class SessionClock(private val wall: () -> Long) : Clock {
    override fun nowMs() = wall()
    override fun monoMs() = Clock.System.monoMs()
    override fun elapsedMs() = SystemClock.elapsedRealtime()
}
