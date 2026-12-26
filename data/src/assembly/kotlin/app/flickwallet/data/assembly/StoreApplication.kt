package app.flickwallet.data.assembly

import android.app.Application
import android.database.sqlite.SQLiteOpenHelper

abstract class StoreApplication : Application() {
    protected fun openWriter(helper: SQLiteOpenHelper): SQLiteWriter {
        check(applicationContext === this)
        return SQLiteWriter.open(helper)
    }
}
