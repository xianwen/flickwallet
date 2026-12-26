package app.flickwallet.data.sync

import android.database.sqlite.SQLiteDatabase
import java.io.File
import app.flickwallet.sync.provider.DispatchWindow

internal class DispatchLedger(file: File, private val beforeHold: () -> Unit = {}) : DispatchWindow.Journal, AutoCloseable {
    private val db = SQLiteDatabase.openOrCreateDatabase(file.also { it.parentFile!!.mkdirs() }, null)
    init {
        db.execSQL("CREATE TABLE IF NOT EXISTS debit(id INTEGER PRIMARY KEY AUTOINCREMENT, at_ms INTEGER, units INTEGER, delivered INTEGER DEFAULT 0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS reduction(id INTEGER PRIMARY KEY, through_id INTEGER)")
        db.execSQL("INSERT OR IGNORE INTO reduction VALUES(1,0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS barrier(id INTEGER PRIMARY KEY, until_ms INTEGER)")
    }
    fun acknowledge(id: Long) {
        db.execSQL("UPDATE debit SET delivered=1 WHERE id=?", arrayOf(id))
    }
    fun compact(now: Long) {
        db.beginTransaction()
        try {
            val keep = number("SELECT COALESCE(MIN(id),9223372036854775807) FROM debit WHERE delivered=0 OR at_ms > ${now - 1000}")
            if (heldUntil() <= now) {
                db.execSQL("UPDATE reduction SET through_id=MAX(through_id,COALESCE((SELECT MAX(id) FROM debit WHERE id < ?),0))", arrayOf(keep))
                db.delete("debit", "id < ?", arrayOf(keep.toString()))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun reduced() = number("SELECT through_id FROM reduction")
    fun details() = number("SELECT COUNT(*) FROM debit")
    fun pages() = number("PRAGMA page_count") * number("PRAGMA page_size")
    private fun number(sql: String) = db.compileStatement(sql).use { it.simpleQueryForLong() }
    override fun prepare(now: Long, units: Int) =
        db.compileStatement("INSERT INTO debit(at_ms,units) VALUES(?,?)").use {
            it.bindLong(1, now)
            it.bindLong(2, units.toLong())
            it.executeInsert().also { id -> check(id > 0) }
        }
    override fun void(id: Long) {
        check(db.delete("debit", "id=?", arrayOf(id.toString())) == 1)
    }
    override fun hold(until: Long) {
        beforeHold()
        db.execSQL("INSERT OR REPLACE INTO barrier VALUES(1,MAX(?,COALESCE((SELECT until_ms FROM barrier WHERE id=1),0)))",
            arrayOf(until))
    }
    override fun heldUntil() = number("SELECT COALESCE(MAX(until_ms),0) FROM barrier")
    override fun charged(now: Long) = number("SELECT COALESCE(SUM(units),0) FROM debit WHERE at_ms > ${now - 1000}").toInt()
    override fun close() = db.close()
}
