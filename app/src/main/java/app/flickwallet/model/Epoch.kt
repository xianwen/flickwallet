package app.flickwallet.model

import app.flickwallet.data.net.ResumeGrace

internal class Epoch(private val grace: ResumeGrace = ResumeGrace.shared) {
    fun begin() = grace.start()
    fun pause() = grace.pause()
}
