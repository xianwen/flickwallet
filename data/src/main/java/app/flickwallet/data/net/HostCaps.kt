package app.flickwallet.data.net

data class HostCaps(
    val ratePerSecond: Double = 0.0,
    val burst: Int = 1,
    val pauseMs: Long = 0,
    val window: RateWindow? = null,
    val methods: Map<String, HostCaps> = emptyMap(),
)

data class RateWindow(val max: Int, val ms: Long) {
    init {
        require(max > 0 && ms > 0) { "window needs max and ms above 0" }
    }

    companion object {
        const val HOUR_MS = 3_600_000L
    }
}
