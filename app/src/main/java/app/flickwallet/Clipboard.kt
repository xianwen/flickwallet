package app.flickwallet

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle

import app.flickwallet.data.format.Money
object Clipboard {
    fun publicClip(label: String, value: String): ClipData = ClipData.newPlainText(label, value)

    @android.annotation.SuppressLint("InlinedApi")
    fun secretClip(label: String, value: String): ClipData = ClipData.newPlainText(label, value).apply {
        description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }

    fun copyText(context: Context, label: String, value: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(publicClip(label, value))
    }

    fun copyPublic(context: Context, label: String, value: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(publicClip(label, Money.plain(value)))
    }
}
