package app.flickwallet.model

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.annotation.StringRes
import app.flickwallet.R
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.data.store.WalletGroup
import app.flickwallet.data.store.WalletRules
import app.flickwallet.data.store.WalletRules.NameKind
import java.util.Locale
import org.xmlpull.v1.XmlPullParser

object GeneratedNames {
    @StringRes
    private fun res(kind: NameKind): Int = when (kind) {
        NameKind.ACCOUNT -> R.string.name_generated_account
        NameKind.WALLET -> R.string.name_generated_wallet
    }

    fun shown(kind: NameKind, n: Int): String = AppText(res(kind), n)

    fun of(e: WalletEntry): WalletEntry = e.nameN?.let { e.copy(name = shown(NameKind.ACCOUNT, it)) } ?: e

    fun of(g: WalletGroup): WalletGroup = g.nameN?.let { g.copy(name = shown(NameKind.WALLET, it)) } ?: g

    @android.annotation.SuppressLint("AppBundleLocaleChanges")
    fun install(context: Context) {
        val app = context.applicationContext ?: context
        val languages: List<Resources> = localeTags(app).map { tag ->
            val config = Configuration(app.resources.configuration).apply { setLocales(LocaleList(Locale.forLanguageTag(tag))) }
            app.createConfigurationContext(config).resources
        }
        WalletRules.forms = { kind, n -> languages.mapTo(linkedSetOf(WalletRules.generatedText(kind, n))) { it.getString(res(kind), n) } }
    }

    private fun localeTags(context: Context): List<String> {
        val parser = context.resources.getXml(R.xml.locales_config)
        try {
            return buildList {
                while (parser.next() != XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType == XmlPullParser.START_TAG && parser.name == "locale") {
                        parser.getAttributeValue(ANDROID_NS, "name")?.let(::add)
                    }
                }
            }
        } finally {
            parser.close()
        }
    }

    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
}
