package app.flickwallet.model

import android.content.Context
import androidx.annotation.StringRes

object AppText {
    @Volatile private var lookup: ((Int, Array<out Any>) -> String)? = null

    fun install(context: Context) {
        val app = context.applicationContext ?: context
        lookup = { id, args -> if (args.isEmpty()) app.getString(id) else app.getString(id, *args) }
    }

    fun install(l: (Int, Array<out Any>) -> String) {
        lookup = l
    }

    operator fun invoke(@StringRes id: Int, vararg args: Any): String =
        checkNotNull(lookup) { "AppText read before FlickApp.onCreate" }(id, args)
}
