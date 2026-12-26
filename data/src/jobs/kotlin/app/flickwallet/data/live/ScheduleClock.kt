package app.flickwallet.data.live

internal object ScheduleClock {
    fun nowMs(): Long = System.currentTimeMillis()
}
