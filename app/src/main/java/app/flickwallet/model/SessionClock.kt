package app.flickwallet.model

import android.os.SystemClock
import app.flickwallet.data.rpc.Clock

internal object SessionClock : Clock {
    override fun nowMs() = Clock.System.nowMs()
    override fun monoMs() = Clock.System.monoMs()
    override fun elapsedMs() = SystemClock.elapsedRealtime()
}
