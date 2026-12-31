package app.flickwallet.model

import android.content.SharedPreferences
import androidx.core.content.edit
import app.flickwallet.data.update.UpdateRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

data class UpdateUi(
    val available: String? = null,
    val banner: String? = null,
    val manual: Manual = Manual.IDLE,
) {
    enum class Manual { IDLE, CHECKING, UP_TO_DATE, FAILED }
}

internal class UpdateCheck(
    private val scope: CoroutineScope,
    private val prefsOf: () -> SharedPreferences,
    private val current: String,
    private val now: () -> Long,
    private val online: StateFlow<Boolean>,
    private val installer: () -> String?,
    private val fetch: suspend () -> String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow(UpdateUi())
    val state: StateFlow<UpdateUi> = _state
    private val fetching = Mutex()

    private val prefs get() = prefsOf()

    init {
        scope.launch(io) { publish() }
    }

    private fun auto(): Boolean = installer() !in FDROID

    private fun stamp(key: String): Long? = if (prefs.contains(key)) prefs.getLong(key, 0L) else null

    private fun publish() {
        val latest = prefs.getString(LATEST, null)
        val dismissed = prefs.getString(DISMISSED, null)
        _state.update {
            it.copy(
                available = UpdateRules.available(latest, current),
                banner = UpdateRules.banner(latest, current, dismissed),
            )
        }
    }

    fun onForeground() {
        scope.launch(io) {
            if (!auto() || !online.value) return@launch
            if (!UpdateRules.autoDue(now(), stamp(CHECKED_AT), stamp(TRIED_AT))) return@launch
            if (!fetching.tryLock()) return@launch
            try {
                val t = now()
                val version = try {
                    fetch()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w(TAG, "update: automatic check failed (${e.javaClass.simpleName})")
                    prefs.edit { putLong(TRIED_AT, t) }
                    return@launch
                }
                answered(version, t)
            } finally {
                fetching.unlock()
            }
        }
    }

    fun checkNow() {
        if (_state.value.manual == UpdateUi.Manual.CHECKING) return
        _state.update { it.copy(manual = UpdateUi.Manual.CHECKING) }
        scope.launch(io) {
            fetching.lock()
            try {
                val t = now()
                val version = try {
                    fetch()
                } catch (e: CancellationException) {
                    _state.update { it.copy(manual = UpdateUi.Manual.IDLE) }
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w(TAG, "update: manual check failed (${e.javaClass.simpleName})")
                    _state.update { it.copy(manual = UpdateUi.Manual.FAILED) }
                    return@launch
                }
                answered(version, t)
                val up = _state.value.available == null
                _state.update { it.copy(manual = if (up) UpdateUi.Manual.UP_TO_DATE else UpdateUi.Manual.IDLE) }
            } finally {
                fetching.unlock()
            }
        }
    }

    private fun answered(version: String, at: Long) {
        prefs.edit { putLong(CHECKED_AT, at); putString(LATEST, version); remove(TRIED_AT) }
        publish()
    }

    fun dismiss() {
        val v = _state.value.banner ?: return
        prefs.edit { putString(DISMISSED, v) }
        _state.update { it.copy(banner = null) }
    }

    fun resetManual() {
        _state.update { if (it.manual == UpdateUi.Manual.CHECKING) it else it.copy(manual = UpdateUi.Manual.IDLE) }
    }

    companion object {
        const val TAG = "FlickUpdate"
        const val CHECKED_AT = "update_checked_at"
        const val TRIED_AT = "update_tried_at"
        const val LATEST = "update_latest"
        const val DISMISSED = "update_dismissed"

        val FDROID = setOf("org.fdroid.fdroid", "org.fdroid.basic")
    }
}
