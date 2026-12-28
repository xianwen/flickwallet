package app.flickwallet.model

import app.flickwallet.R
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class PhraseGate {
    sealed interface Step {
        data object Warning : Step
        data object Authenticating : Step
        class Shown(val words: List<String>) : Step {
            override fun toString() = "Shown(${words.size} words)"
        }
    }

    var step: Step by mutableStateOf(Step.Warning)
        private set

    var error: String? by mutableStateOf(null)
        private set

    enum class Outcome {
        SHOWN,
        LEAVE,
        REGATED,
        KEY_CHANGED,
        ERROR,
    }

    private var stoppedDuringPrompt = false

    fun confirm(): Boolean {
        if (step != Step.Warning) return false
        stoppedDuringPrompt = false
        error = null
        step = Step.Authenticating
        return true
    }

    fun authDone(words: List<String>?, started: Boolean): Outcome =
        authDone(if (words == null) PhraseReveal.Cancelled else PhraseReveal.Words(words), started)

    fun authDone(result: PhraseReveal, started: Boolean): Outcome {
        val interrupted = stoppedDuringPrompt || !started
        val asked = step == Step.Authenticating
        stoppedDuringPrompt = false
        step = Step.Warning
        return when {
            !asked -> Outcome.REGATED
            result is PhraseReveal.KeyChanged -> Outcome.KEY_CHANGED
            result is PhraseReveal.Failed -> {
                error = result.message
                Outcome.ERROR
            }
            interrupted -> Outcome.REGATED
            result is PhraseReveal.Words && result.words.isNotEmpty() -> {
                step = Step.Shown(result.words)
                Outcome.SHOWN
            }
            else -> Outcome.LEAVE
        }
    }

    fun onStop() {
        if (step is Step.Shown) step = Step.Warning
        if (step == Step.Authenticating) stoppedDuringPrompt = true
    }

    fun clear() {
        stoppedDuringPrompt = false
        error = null
        step = Step.Warning
    }
}

sealed interface PhraseReveal {
    class Words(val words: List<String>) : PhraseReveal {
        override fun toString() = "Words(${words.size} words)"
    }

    data object Cancelled : PhraseReveal

    data class KeyChanged(val walletId: Long?) : PhraseReveal

    data class Failed(val message: String) : PhraseReveal

    companion object {
        val NOT_SHOWN: String get() = AppText(app.flickwallet.R.string.backup_not_shown)
    }
}
