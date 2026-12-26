package app.flickwallet.data.live

enum class LiveMode { CONNECTING, LIVE, POLLING }

data class LiveState(
    val mode: LiveMode = LiveMode.CONNECTING,
    val lastHeadAtMs: Long? = null,
    val head: Long? = null,
)
