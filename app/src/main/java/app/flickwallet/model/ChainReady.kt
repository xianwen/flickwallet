package app.flickwallet.model

import android.content.SharedPreferences
import androidx.core.content.edit
import app.flickwallet.core.ChainKind

internal object ChainReady {
    val KEYS: Map<ChainKind, String> = mapOf(
        ChainKind.BTC to AppModel.BTC_READY,
        ChainKind.TRON to AppModel.TRON_READY,
        ChainKind.SOLANA to AppModel.SOLANA_READY,
    )

    fun pending(prefs: SharedPreferences): Boolean = KEYS.values.any { !prefs.getBoolean(it, false) }

    fun set(prefs: SharedPreferences, chain: ChainKind, ready: Boolean) {
        val key = KEYS[chain] ?: return
        prefs.edit { putBoolean(key, ready) }
    }
}
