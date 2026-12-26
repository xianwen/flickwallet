package app.flickwallet.data.rpc


import app.flickwallet.time.Clock as TimeClock
interface Clock : TimeClock {
    object System : Clock {
        override fun nowMs() = java.lang.System.currentTimeMillis()
        override fun monoMs() = monoNs() / 1_000_000
        fun monoNs() = java.lang.System.nanoTime()
    }
}
